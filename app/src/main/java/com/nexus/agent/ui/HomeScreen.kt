package com.nexus.agent.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.nexus.agent.R
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.AgentState
import com.nexus.agent.agent.ChatAttachment
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.CodingStageState
import com.nexus.agent.agent.CodingStep
import com.nexus.agent.agent.DeepOpinion
import com.nexus.agent.agent.DeepStep
import com.nexus.agent.agent.DeepThink
import com.nexus.agent.agent.DeviceTools
import com.nexus.agent.agent.GeneratedFileAttachment
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.PlanStep
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ReadReceipts
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.StepStatus
import com.nexus.agent.agent.TaskProgressUi
import com.nexus.agent.agent.ThoughtPolicy
import com.nexus.agent.agent.VideoEditor
import com.nexus.agent.agent.WebAnswer
import com.nexus.agent.agent.WebSource
import com.nexus.agent.ai.ForceDeviceCommand
import com.nexus.agent.ai.OfflineChatPolicy
import com.nexus.agent.data.AgentGem
import com.nexus.agent.agent.VideoChat
import com.nexus.agent.agent.VideoRouting
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.Settings
import com.nexus.agent.data.StepLog
import com.nexus.agent.voice.VoiceSpeakerGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sin

/** 1.0.26 — `사진 찍어 올리기` 카메라 임시 파일 이름 (cacheDir/camera_capture_*.jpg) */
object CameraCapture {
    fun tempFileName(timestamp: String): String = "camera_capture_$timestamp.jpg"
}

/**
 * 1.0.29 — 채팅 입력창 도우미 (순수 Kotlin, 단위 테스트 대상).
 *
 * 안드로이드 소프트 키보드(IME)의 엔터는 `ImeAction.Send` 이벤트가 아니라 줄바꿈 문자(`\n`)로
 * 들어오는 경우가 많아, 입력 글자가 바뀔 때(`onValueChange`) 끝이 두 줄바꿈(`\n\n` / `\r\n\r\n`)으로
 * 바뀌었는지를 비교해 엔터 두 번을 감지한다.
 */
object ComposerHelper {
    /** 비교용으로 CRLF 를 LF 로 맞춘다 */
    private fun normalize(text: String): String = text.replace("\r\n", "\n")

    /** 끝에 붙은 줄바꿈·공백을 모두 걷어 낸다 ("고양이\n\n" → "고양이") */
    fun stripTrailingNewlines(text: String): String = text.trimEnd('\n', '\r', ' ', '\t')

    /**
     * 엔터를 두 번 연속 눌러 전송해야 하는지.
     *  - 새 글[next]가 `\n\n` 또는 `\r\n\r\n` 으로 끝나고
     *  - 이전 글[prev]에 새 내용이 추가된 것이 아니라 줄바꿈만 붙었으며
     *  - 앞쪽 실제 내용(`trimEnd()`)이 비어 있지 않을 때 true.
     * 엔터만 두 번(내용 없음)이면 false — 전송하지 않는다.
     */
    fun shouldSendOnDoubleEnter(prev: String, next: String): Boolean {
        if (next == prev) return false
        val n = normalize(next)
        if (!n.endsWith("\n\n")) return false
        val content = stripTrailingNewlines(n)
        if (content.isBlank()) return false
        // 줄바꿈만 새로 붙었는지: 이전 글의 내용과 같아야 한다(다른 글이 붙여넣어진 경우는 제외)
        return content == stripTrailingNewlines(normalize(prev))
    }

    /**
     * 내용 없이 엔터만 두 번 눌러 빈 줄이 쌓인 경우 — 전송하지 않고 줄바꿈만 정리한다.
     */
    fun isBlankDoubleEnter(prev: String, next: String): Boolean {
        if (next == prev) return false
        val n = normalize(next)
        if (!n.endsWith("\n\n")) return false
        return stripTrailingNewlines(n).isBlank()
    }
}

/** 왼쪽 사이드바에 나오는 작업공간 (1.0.24 — 예약은 채팅 능력으로, 라이브 카메라는 통화 화면으로 통합) */
/** 1.0.125 — 로고 호흡(2600ms 왕복)을 이 칸 수로 양자화해 약 186ms 마다 1회만 재그리기 (GPU 렉 박멸) */
private const val LOGO_BREATH_STEPS = 14

internal data class WorkspaceItem(val screen: Screen, val title: String, val subtitle: String, val glyph: Glyph)

internal val workspaceItems = listOf(
    // 1.0.34 — 젠스파크식 멀티 에이전트 협업실
    WorkspaceItem(Screen.AUTOMATION, "자동화", "여러 AI가 역할을 나눠 협업", Glyph.TEAM),
    WorkspaceItem(Screen.PROJECTS, "프로젝트", "주제별 지시사항과 참고 자료", Glyph.PROJECT),
    WorkspaceItem(Screen.LIBRARY, "라이브러리", "자료·이미지·동영상·문서 보관", Glyph.LIBRARY),
    WorkspaceItem(Screen.ARTIFACTS, "아티팩트 보관함", "코딩 결과물 미리보기·편집", Glyph.ARTIFACT),
    WorkspaceItem(Screen.VIDEO, "동영상", "Agnes AI 생성 · 편집 · AI 피드백", Glyph.VIDEO),
    WorkspaceItem(Screen.IMAGE, "이미지", "나노바나나(Google Gemini) 이미지 생성 · 편집", Glyph.PHOTO),
    // `</> 코딩` — 누르면 편집기가 아니라 코딩 능력이 켜진 새 일반 채팅이 열린다
    WorkspaceItem(Screen.CODE, "코딩", "코딩 능력이 켜진 새 채팅", Glyph.CODE),
    WorkspaceItem(Screen.AGENT, "에이전트", "제미나이 Gem처럼 역할·성격·참고자료·권한", Glyph.AGENT),
    WorkspaceItem(Screen.CLOUD, "원격 조종", "다른 기기 연결과 제어", Glyph.REMOTE),
    WorkspaceItem(Screen.PLUGINS, "플러그인", "기본 능력·확장 도구 켜고 끄기", Glyph.PLUGIN),
)

/**
 * 1.0.37 — 사이드바 3그룹 대개편: `대화` · `스튜디오` · `에이전트 & 설정`.
 * 기존 [workspaceItems](10종)는 화면 이동·테스트 호환을 위해 그대로 두고, 사이드바는 쓰기 쉬운 3그룹으로 다시 묶는다.
 */
internal const val SIDEBAR_GROUP_CHAT = "대화"
internal const val SIDEBAR_GROUP_STUDIO = "스튜디오"
internal const val SIDEBAR_GROUP_AGENT = "에이전트 & 설정"

internal val sidebarStudioItems = listOf(
    WorkspaceItem(Screen.AUTOMATION, "자동화", "여러 AI가 역할을 나눠 협업", Glyph.TEAM),
    WorkspaceItem(Screen.IMAGE, "이미지", "나노바나나(Google Gemini) 이미지 생성 · 편집", Glyph.PHOTO),
    WorkspaceItem(Screen.VIDEO, "동영상", "Agnes AI 생성 · 편집 · AI 피드백", Glyph.VIDEO),
    WorkspaceItem(Screen.ARTIFACTS, "아티팩트", "코딩 결과물 미리보기·편집", Glyph.ARTIFACT),
    WorkspaceItem(Screen.LIBRARY, "자료실", "자료·이미지·동영상·문서 보관", Glyph.LIBRARY),
)

internal val sidebarAgentItems = listOf(
    WorkspaceItem(Screen.AGENT, "에이전트(Gem)", "제미나이 Gem처럼 역할·성격·참고자료·권한", Glyph.AGENT),
    WorkspaceItem(Screen.PLUGINS, "플러그인", "기본 능력·확장 도구 켜고 끄기", Glyph.PLUGIN),
    WorkspaceItem(Screen.SCHEDULES, "예약", "매일·한 번 예약 작업", Glyph.SCHEDULE),
    WorkspaceItem(Screen.SETTINGS, "설정", "API 키 · 계정 · 금고 · 알림", Glyph.GEAR),
)

internal data class SidebarGroup(val title: String, val items: List<WorkspaceItem>)

internal val sidebarGroups = listOf(
    SidebarGroup(SIDEBAR_GROUP_STUDIO, sidebarStudioItems),
    SidebarGroup(SIDEBAR_GROUP_AGENT, sidebarAgentItems),
)

/**
 * 1.0.36 — 사이드바 대화 목록에서 모드 배지가 붙은 대화를 누르면 해당 화면·모드와 대화 내역을 그대로 복원해 이어서 대화한다.
 *  - 이미지/동영상: 전용 대화형 화면(ImageScreen/VideoScreen)에 저장된 말풍선을 그대로 복원
 *  - 자동화: 협업실 세션을 열고 AutomationScreen 으로 이동
 *  - 코딩/학습/글쓰기/검색/심층: 메인 채팅을 복원하고 해당 모드 토글을 켠다
 *
 * 1.0.38 — 사이드바가 [NexusRoot] 최상위 푸시 분할 레이아웃으로 승격하면서 이 함수도 최상위로 옮겼다.
 */
internal fun openSessionFromList(app: NexusApp, s: ChatSession, go: (Screen) -> Unit): Boolean {
    // 1.0.46 — AI 가 답변·생성 중이어도 사이드바에서 다른 대화를 바로 선택할 수 있다.
    //          AgentEngine.switchSession 이 진행 중이던 이전 방 작업을 안전하게 취소하고 새 방으로 즉시 전환한다.
    // 1.0.48 — 선택한 방 전환이 실패하면 false 를 돌려 화면·하이라이트가 엉뚱한 방을 가리키지 않게 한다.
    when (s.mode) {
        ChatSession.MODE_IMAGE -> {
            if (!app.agent.switchSession(s.id)) return false
            app.imageChat.openSession(s); go(Screen.IMAGE)
        }
        ChatSession.MODE_VIDEO -> {
            if (!app.agent.switchSession(s.id)) return false
            app.videoChat.openSession(s); go(Screen.VIDEO)
        }
        ChatSession.MODE_TEAM -> {
            // 1.0.75 — 자동화 대화방은 AgentTeamEngine 소유다. 일반 채팅 에이전트(AgentEngine)를 이 방으로 전환하지 않는다.
            //          (전환하면 자동화가 끝난 뒤 홈 채팅이 그 방을 물려받아 일반 채팅 AI 가 튀어나온다)
            if (!com.nexus.agent.agent.AutomationChatGuard.canAgentUseRoom(s.mode)) {
                val target = com.nexus.agent.agent.TeamFlow.matchChatSession(app.team.sessions.value, s.id, s.title, s.updatedAt)
                if (target != null) target.let { app.team.openSession(it.id) } else app.team.newSession()
                go(Screen.AUTOMATION)
                return true
            }
            return false
        }
        else -> {
            if (!app.agent.switchSession(s.id)) return false
            val st = app.settings
            // 1.0.119 [P1-7] — 어떤 모드로 바꾸든 먼저 이전 능력 모드를 전부 끄고 새 모드만 켠다 (코딩 모드 고착 제거)
            st.clearAbilities()
            when (s.mode) {
                ChatSession.MODE_CODING -> st.codingMode = true
                ChatSession.MODE_WRITING -> st.writingMode = true
                ChatSession.MODE_LEARNING -> st.learningMode = true
                ChatSession.MODE_SEARCH -> st.searchMode = Settings.SEARCH_QUICK
                ChatSession.MODE_DEEP -> st.searchMode = Settings.SEARCH_DEEP
                else -> { /* clearAbilities() 로 이미 일반 모드로 초기화됨 */ }
            }
        }
    }
    return true
}

/** 1.0.104 — 상단 플로팅 유리 바가 차지하는 세로 공간(48dp 바 + 상하 4dp 패딩) — 스크롤 컨텐츠가 첫 메시지를 바 아래에서 시작하도록 */
internal val FLOATING_TOP_BAR_SPACE = 56.dp

/** 1.0.104 — 빈 채팅 화면 추천 캡슐 카드 4개(누르면 입력창에 바로 들어간다) */
/** 1.0.106 — 홈 물방울 액션 버튼 하나의 명세: 큰 벡터 아이콘 중심 + 아주 짧은 보조 라벨(2자) + 접근성 설명 */
internal data class HomeDewAction(
    val glyph: Glyph,
    val label: String,
    val prompt: String,
    val description: String,
)

/** 1.0.106 — 2×2 긴 문장 제안 카드 제거 → 오브 주변에 자연스럽게 떠 있는 원형 물방울 아이콘 버튼 5개 (마이크 · 그림 · 검색 · 코드 · 파일) */
internal val HOME_DEW_ACTIONS: List<HomeDewAction> = listOf(
    HomeDewAction(Glyph.MIC, "음성", "", "음성으로 말하기"),
    HomeDewAction(Glyph.PHOTO, "그림", "그림 그려줘: ", "이미지 만들기"),
    HomeDewAction(Glyph.SEARCH, "검색", "검색해줘: ", "웹 검색하기"),
    HomeDewAction(Glyph.CODE, "코드", "코드 짜줘: ", "코드 작성하기"),
    HomeDewAction(Glyph.ATTACH, "파일", "", "파일 첨부하기"),
)

/** 1.0.106 — 홈 물방울 액션 버튼 배치(오브 주변 5곳: 좌상·우상·좌·우·하) — (horizontalBias, verticalBias) -1..1 */
internal fun homeDewActionBias(index: Int): Pair<Float, Float> = when (index % 5) {
    0 -> -1f to -1f
    1 -> 1f to -1f
    2 -> -1f to 0f
    3 -> 1f to 0f
    else -> 0f to 1f
}

/** 1.0.22 — Claude 모바일 앱처럼 초미니멀한 Composer-first 홈 채팅. 1.0.38부터 사이드바는 [NexusRoot] 가 그린다. */
@Composable
fun HomeScreen(activity: MainActivity, go: (Screen) -> Unit, onMenu: () -> Unit = {}) {
    val app = activity.app
    val context = LocalContext.current
    val state by app.agent.state.collectAsState()
    val chat by app.agent.chat.collectAsState()
    val sessions by app.sessionStore.sessions.collectAsState()
    val activeSessionId by app.agent.activeSessionId.collectAsState()
    val projects by app.projects.items.collectAsState()
    val activeProjectName = remember(sessions, activeSessionId, projects) {
        val pid = sessions.firstOrNull { it.id == activeSessionId }?.projectId
        projects.firstOrNull { it.id == pid }?.name.orEmpty()
    }
    // 1.0.25 — 현재 대화방에 연결된 커스텀 에이전트(Gem) 배지
    val gems by app.gems.items.collectAsState()
    val activeGemId = sessions.firstOrNull { it.id == activeSessionId }?.gemId
    val activeGem = remember(gems, activeGemId) { gems.firstOrNull { it.id == activeGemId } }
    // 1.0.45 — 지금 보고 있는 대화방이 로컬 AI 전용(오프라인) 대화방인지
    val activeLocalOnly = remember(sessions, activeSessionId) { sessions.firstOrNull { it.id == activeSessionId }?.isLocalOnly == true }
    val connected by NexusAccessibilityService.connected.collectAsState()
    val activeModel by app.router.active.collectAsState()
    // 1.0.66 — 게스트(로그아웃) 상태에서는 기본 채팅 + 로그인/회원가입만 보여 준다
    val account by app.sync.account.collectAsState()
    val loggedIn = account != null
    val listening by activity.listening
    val settingsVer by app.settings.version.collectAsState()
    val keysVer by app.secure.version.collectAsState()
    // 1.0.42 — 라우팅 후보 계산(디스크·ConnectivityManager·정렬)을 IO 로 빼고, 새 계산이 끝날 때까지 이전 값을 유지해 깜빡임을 막는다
    var usableCount by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(settingsVer, keysVer) {
        usableCount = withContext(Dispatchers.IO) { runCatching { app.router.candidates().size }.getOrDefault(0) }
    }
    val agentName = remember(settingsVer) { app.settings.agentNameOr() }
    val codingMode = remember(settingsVer) { app.settings.codingMode }
    val deepThink = remember(settingsVer) { app.settings.deepThink }
    val writingMode = remember(settingsVer) { app.settings.writingMode }
    val searchMode = remember(settingsVer) { app.settings.searchMode }
    // 1.0.35 — 제미나이식 대화형 `이미지 만들기` 능력 토글 + 비율
    val imageMode = remember(settingsVer) { app.settings.imageMode }
    val imageRatio = remember(settingsVer) { app.settings.imageRatio }
    // 1.0.36 — 제미나이식 `학습`(Guided Learning) · `동영상 만들기` 능력 토글
    val learningMode = remember(settingsVer) { app.settings.learningMode }
    val videoMode = remember(settingsVer) { app.settings.videoMode }
    val videoAspect = remember(settingsVer) { app.settings.videoAspect }
    // 1.0.49 — 프롬프트 보조 토글 (목적별 프롬프트 구조화·보강)
    val promptAssist = remember(settingsVer) { app.settings.promptAssistEnabled }
    val videoEngine = remember(settingsVer) { app.settings.videoEngine }
    var input by rememberSaveable { mutableStateOf("") }
    var toolsOpen by rememberSaveable { mutableStateOf(false) }
    var attachments by remember { mutableStateOf<List<ChatAttachment>>(emptyList()) }
    // 1.0.43 — 특정 말풍선을 인용해 답장할 대상
    var replyTarget by remember { mutableStateOf<ChatItem?>(null) }
    // 1.0.112 — 말 다듬기를 입력창 오른쪽 버튼에서 `+` 메뉴 안으로 옮겼다 (입력창 주 버튼 1개 유지)
    var rewriting by remember { mutableStateOf(false) }
    val rewriteScope = rememberCoroutineScope()
    val latestInput by androidx.compose.runtime.rememberUpdatedState(input)
    fun rewriteInput() {
        if (rewriting || input.isBlank() || state.running) return
        val source = input
        rewriting = true
        rewriteScope.launch {
            try {
                val refined = withContext(Dispatchers.IO) { app.agent.rewritePromptNow(source) }
                if (refined.isNotBlank() && latestInput == source) input = refined
            } finally {
                rewriting = false
            }
        }
    }

    // `＋` 도구 시트: 사진·파일 첨부 (1.0.23 — 사용자가 준 첨부 자료는 라이브러리에도 저장)
    fun addAttachment(uri: Uri) {
        val att = AttachmentReader.read(context, uri)
        if (att != null) {
            attachments = attachments + att
            val name = AttachmentReader.fileName(context, uri)
            val mime = context.contentResolver.getType(uri).orEmpty()
            runCatching {
                if (app.library.items.value.none { it.name == name && it.source == "첨부 자료" }) {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching
                    app.library.addBytes(bytes, name, "첨부 자료", mime = mime, allowAny = true)
                }
            }
        } else activity.toast("파일을 읽지 못했어요")
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addAttachment(uri)
    }

    // 1.0.26 — `사진 찍어 올리기`: FileProvider 임시 URI(cacheDir/camera_capture_*.jpg)로 카메라 촬영 → 즉시 첨부 배지로
    var pendingCameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = pendingCameraUri
        if (ok && uri != null) addAttachment(uri) else activity.toast("사진을 찍지 않았어요")
    }
    fun launchCamera() {
        runCatching {
            val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val file = File(context.cacheDir, CameraCapture.tempFileName(ts))
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            pendingCameraUri = uri
            cameraLauncher.launch(uri)
        }.onFailure { activity.toast("카메라를 열지 못했어요: ${it.message?.take(60)}") }
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) launchCamera() else activity.toast("사진을 찍으려면 카메라 권한이 필요해요")
    }
    fun takePhoto() {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) launchCamera() else cameraPermission.launch(Manifest.permission.CAMERA)
    }

    val started = chat.any { it.role == Role.USER } || state.running
    val lastUserText = chat.lastOrNull { it.role == Role.USER }?.text.orEmpty()

    // 에러가 나도 방금 적은 입력을 지우지 않는다 (다시 시도 버튼과 함께)
    LaunchedEffect(state.finishedAt) {
        if (state.finishedAt > 0 && state.lastStatus == "failed" && System.currentTimeMillis() - state.finishedAt < 3000) {
            if (input.isBlank() && lastUserText.isNotBlank() && lastUserText.length < 300) input = lastUserText
        }
    }
    // 첫 요청 직전에 AI 서버 연결을 미리 맺어 딜레이를 줄인다
    LaunchedEffect(input.isNotEmpty()) { if (input.isNotEmpty()) app.router.prewarm() }
    // 1.0.112 — 채팅방을 열거나 다른 기기에서 이어 쓴 대화를 바로 당겨온다
    LaunchedEffect(activeSessionId) { runCatching { app.sync.onChatVisible() } }
    // 1.0.36 — 피클식 친구 채팅: 앱이 켜져 있고 한동안 조용하면 AI가 대화 맥락을 이어 가볍게 먼저 말을 건다 (1.0.59: 최소 3분)
    LaunchedEffect(settingsVer) {
        while (true) {
            kotlinx.coroutines.delay(5_000L)
            app.agent.maybeProactiveNudge()
        }
    }

    fun send() {
        val t = input.trim()
        if (t.isEmpty() && attachments.isEmpty()) return
        // 1.0.43 — 인용 답장이면 원문 맥락을 함께 AgentEngine 에 전달한다
        val rep = replyTarget
        if (rep != null && rep.text.isNotBlank()) {
            val who = if (rep.role == Role.USER) "나" else agentName
            app.agent.submitWithReply(t, attachments, rep.time, who, rep.text)
        } else {
            app.agent.submit(t, attachments)
        }
        replyTarget = null
        input = ""
        attachments = emptyList()
        // 1.0.85 — 전송한 뒤에는 3초 뒤 상시 마이크 감시가 자동으로 복구된다
        com.nexus.agent.voice.AlwaysOnVoiceService.setChatTypingPaused(false)
    }

    fun openCall() {
        toolsOpen = false
        activity.startVoiceCall()
    }

    // 새 대화: 이미 빈 새 대화 화면이면 대화방을 또 만들지 않고 닫기만 한다
    fun startNewChat() {
        if (chat.none { it.role == Role.USER } && !state.running) return
        app.agent.newSession()
    }

    // 1.0.45 — 오프라인 안내에서 [새 로컬 AI 채팅으로 분리]: 실패한 메시지를 새 로컬 AI 대화방 입력창에 담아 준다
    fun switchToLocalChat() {
        if (state.running) return
        val failedText = chat.lastOrNull { it.sendFailed }?.text.orEmpty()
        if (app.agent.newLocalChat()) {
            replyTarget = null
            attachments = emptyList()
            input = failedText
        }
    }

    // 1.0.93 — [이 대화에서 로컬 AI로 이어 답하기]: 방을 그대로 두고 로컬로 전환한 뒤 실패한 메시지를 바로 재전송
    fun continueCurrentChatWithLocal() {
        if (state.running) return
        replyTarget = null
        attachments = emptyList()
        input = ""
        app.agent.continueCurrentChatWithLocal()
    }

    // 1.0.103 — Apple Liquid Glass: 배경 뒤에 무채색 앰비언트 광원
    // 1.0.104 — 진짜 실시간 백드롭 블러: 장면(AmbientBackdrop + 스크롤/웰컴 콘텐츠)을 소스 레이어로 기록하고,
    //           유리 버튼·컴포저가 그 레이어를 자기 모양대로 굴절·블러해 그린다.
    // 1.0.108 — 화면 가장자리의 가짜 물방울 그림은 완전히 제거하고, 화면 루트에서
    //           LocalBackdropBlurState 를 제공해 모든 버튼이 파라미터 없이도 실제 굴절 물방울 렌즈가 되게 한다.
    val scrollVelocity = rememberScrollVelocityState()
    val backdrop = rememberBackdropBlurState()
    CompositionLocalProvider(LocalBackdropBlurState provides backdrop) {
    Box(Modifier.fillMaxSize().background(NexusColors.Bg)) {
        Box(Modifier.fillMaxSize().testTag("nox_home_root").semantics { contentDescription = "NOX 홈 화면" }) {
            // ① 채팅 컬럼 — 1.0.112: ChatColumn 은 화면 **전체 폭**으로 깔고(백드롭 소스·상하단 페이드가 풀폭),
            //    읽기 텍스트/말풍선 컬럼만 안쪽에서 widthIn(max = 760.dp) 중앙 정렬한다.
            //    (이전엔 760dp 상자 안쪽에 ScrollEdgeFade·backdropSource 가 들어가 넓은 태블릿에서 좌우가 각지게 절단돼 보였다)
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                Box(Modifier.fillMaxSize()) {
                    ChatColumn(
                        activity = activity,
                        sessionId = activeSessionId ?: 0L,
                        chat = chat,
                        state = state,
                        activeModel = activeModel,
                        started = started,
                        input = input,
                        onInput = { input = it },
                        backdrop = backdrop,
                        scrollVelocity = scrollVelocity,
                        topInset = FLOATING_TOP_BAR_SPACE,
                        attachments = attachments,
                        onRemoveAttachment = { a -> attachments = attachments - a },
                        onPickAttachment = {
                            toolsOpen = false
                            runCatching { filePicker.launch(arrayOf("*/*")) } // 1.0.25 — 모든 파일 형식 첨부 가능
                        },
                        listening = listening,
                        agentName = agentName,
                        projectName = activeProjectName,
                        codingMode = codingMode,
                        onCodingModeOff = { app.settings.codingMode = false },
                        deepThink = deepThink,
                        onDeepThinkOff = { app.settings.deepThink = false },
                        writingMode = writingMode,
                        onWritingModeOff = { app.settings.writingMode = false },
                        searchMode = searchMode,
                        onSearchModeOff = { app.settings.searchMode = "off" },
                        imageMode = imageMode,
                        onImageModeOff = { app.settings.imageMode = false },
                        imageRatio = imageRatio,
                        onImageRatioChange = { app.settings.imageRatio = it },
                        learningMode = learningMode,
                        onLearningModeOff = { app.settings.learningMode = false },
                        videoMode = videoMode,
                        onVideoModeOff = { app.settings.videoMode = false },
                        videoAspect = videoAspect,
                        onVideoAspectChange = { app.settings.videoAspect = it },
                        videoEngine = videoEngine,
                        usableCount = usableCount,
                        connected = connected,
                        loggedIn = loggedIn,
                        send = ::send,
                        onCall = { openCall() },
                        onTools = { toolsOpen = true },
                        go = go,
                        gems = gems,
                        activeGem = activeGem,
                        onSelectGem = { gemId -> app.agent.setActiveGem(gemId) },
                        replyTarget = replyTarget,
                        onReplyChange = { replyTarget = it },
                        localOnly = activeLocalOnly,
                        onContinueLocal = { continueCurrentChatWithLocal() },
                        onSwitchLocal = { switchToLocalChat() },
                    )
                }
            }
            // ② 상단 — 1.0.106: 고정 바 해체, 양쪽 모서리에 독립된 투명 물방울 버튼만 (가운데는 뻥 뚫림)
            TopBar(
                activity,
                newEnabled = true,
                onMenu = onMenu,
                onNew = { startNewChat() },
                loggedIn = loggedIn,
                onLogin = { go(Screen.CLOUD) },
                backdrop = backdrop,
                scroll = scrollVelocity,
                modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding(),
            )
        }

        // ── 입력창 `＋` 도구 시트 ──
        if (toolsOpen) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { toolsOpen = false },
                sheetState = sheetState,
                containerColor = NexusColors.Panel,
                contentColor = NexusColors.Text,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
                dragHandle = { BottomSheetDefaults.DragHandle(color = NexusColors.Line) },
            ) {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
                    // 1.0.24 — `+` 시트: 사진·파일 첨부 · 사진 찍어 올리기 · 글쓰기 · 검색 · 심층리서치 · 깊게 생각하기 · 코딩 · 이미지 만들기 · 동영상 만들기 · 예약하기
                    ToolRow(Glyph.ATTACH, "사진 · 파일 첨부", "사진은 눈으로 보고, 글 파일은 내용을 읽어요") {
                        toolsOpen = false
                        runCatching { filePicker.launch(arrayOf("*/*")) } // 1.0.25 — 모든 파일 형식 첨부 가능
                    }
                    ToolRow(Glyph.CAMERA, "사진 찍어 올리기", "카메라로 바로 찍어 채팅에 첨부해요") {
                        toolsOpen = false
                        takePhoto()
                    }
                    // 1.0.112 — 말 다듬기: 입력창 오른쪽 별도 버튼을 없애고 이 메뉴로 수납 (기능 그대로)
                    ToolRow(
                        Glyph.PENCIL,
                        if (rewriting) "말 다듬는 중…" else "말 다듬기",
                        "입력한 요청을 보내기 좋은 말투로 다듬어요",
                    ) {
                        if (!rewriting && input.isNotBlank() && !state.running) {
                            toolsOpen = false
                            rewriteInput()
                        }
                    }
                    // 1.0.112 — 헤더에서 뺀 음성 읽기 토글을 `+` 메뉴로 수납 (기능 100% 유지)
                    val voiceVer by app.settings.version.collectAsState()
                    val voiceOn = remember(voiceVer) { VoiceFeedbackToggle.isOn(app.settings.voiceFeedback) }
                    ToolRow(
                        if (voiceOn) Glyph.SOUND else Glyph.SOUND_OFF,
                        "음성 읽기",
                        if (voiceOn) "켜짐 · 답변을 목소리로 읽어요 · 끄면 읽던 소리도 바로 멈춰요" else "꺼짐 · 답변을 목소리로 읽어 줄까요?",
                        trailing = { MiniSwitch(voiceOn) },
                    ) {
                        val nowOn = VoiceFeedbackToggle.isOn(app.settings.voiceFeedback)
                        if (nowOn) app.speaker.stop()
                        app.settings.voiceFeedback = VoiceFeedbackToggle.next(app.settings.voiceFeedback)
                    }
                    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(0.5.dp).background(NexusColors.Line.copy(alpha = 0.6f)))
                    if (loggedIn) {
                        Text(
                            "능력 · 여러 개를 동시에 켜서 조합할 수 있어요",
                            color = NexusColors.Faint, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.2.sp, modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
                        )
                        AbilityToggleRow(Glyph.PENCIL, "글쓰기", "독후감·에세이·보고서·기사·대본·메일 — 문체와 구성을 다듬어 써요", writingMode) { app.settings.writingMode = !writingMode }
                        AbilityToggleRow(Glyph.SEARCH, "검색", "빠른 웹 검색 — 상위 2~3개 페이지 핵심만 읽고 출처 번호로 답해요", searchMode == "search") { app.settings.searchMode = if (searchMode == "search") "off" else "search" }
                        AbilityToggleRow(Glyph.RESEARCH, "심층리서치", "다단계 재검색 + 상위 6개 페이지 정독 → 구조화된 리서치 보고서", searchMode == "deep") { app.settings.searchMode = if (searchMode == "deep") "off" else "deep" }
                        AbilityToggleRow(Glyph.DEEP, "깊게 생각하기", "여러 AI가 병렬로 분석하고 하나로 종합해요", deepThink) { app.settings.deepThink = !deepThink }
                        AbilityToggleRow(Glyph.CODE, "코딩", "요구사항 분석 → 설계 → 코드 → 아티팩트", codingMode) { app.settings.codingMode = !codingMode }
                        AbilityToggleRow(Glyph.PHOTO, "이미지 만들기", "채팅처럼 말하면 바로 이미지를 만들고 이어서 수정해요", imageMode) { app.settings.imageMode = !imageMode }
                        AbilityToggleRow(Glyph.VIDEO, "동영상 만들기", "채팅처럼 말하면 바로 동영상을 만들고 이어서 수정해요", videoMode) { app.settings.videoMode = !videoMode }
                        AbilityToggleRow(Glyph.BOOK, "학습", "답을 바로 주지 않고 2~3단계 로드맵·힌트로 스스로 풀게 이끄는 학습 코치", learningMode) { app.settings.learningMode = !learningMode }
                        // 1.0.49 — 프롬프트 보조: 목적에 맞게 요청을 구조화·보강해 AI 에 넘긴다 (화면엔 원문 그대로)
                        AbilityToggleRow(Glyph.DEEP, "프롬프트 보조", "목적(자료조사·코딩·글쓰기·학습·일반대화)에 맞게 요청을 구조화·보강해 AI 에 넘겨요 · 화면 말풍선엔 원문 그대로", promptAssist) { app.settings.promptAssistEnabled = !promptAssist }
                        // 1.0.57 — 프롬프트 자동수정 토글 제거: 입력창 보내기 버튼 옆 전용 버튼으로 이동
                        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(0.5.dp).background(NexusColors.Line.copy(alpha = 0.6f)))
                        ToolRow(Glyph.SCHEDULE, "예약하기", "\"매일 밤 9시 반에 …\"처럼 말로 예약 — 등록·조회·관리") { toolsOpen = false; go(Screen.SCHEDULES) }
                    } else {
                        // 1.0.66 — 게스트(로그아웃) 상태: 계정 기능(능력 토글·예약) 없이 기본 채팅과 로그인/회원가입만
                        Text(
                            "로그인하면 글쓰기 · 검색 · 이미지 · 동영상 · 코딩 · 예약 능력이 열려요",
                            color = NexusColors.Faint, fontSize = 11.5.sp, lineHeight = 16.sp,
                            modifier = Modifier.padding(start = 2.dp, bottom = 4.dp),
                        )
                        ToolRow(Glyph.CLOUD, "로그인 · 회원가입", "로그인하면 내 설정 · API 키 · 얼굴인식 · 목소리가 계정별로 저장되고 복원돼요") {
                            toolsOpen = false
                            go(Screen.CLOUD)
                        }
                    }
                }
            }
        }

        // ── 전체 화면 라이브 음성 통화는 1.0.73부터 [NexusRoot] 가 사이드바까지 덮는 루트 최상단에 그린다 ──
    }
    }
}

/**
 * 1.0.112 — ChatGPT · Claude · Gemini 식 읽기 중심 채팅 배치 토큰.
 *  - 본문 15.5sp · 줄간격 1.58× (24.5sp) · 턴 사이 22dp · 읽기 컬럼 최대 760dp 중앙 정렬
 *  - 상단 헤더 52dp 3슬롯(메뉴 · 모델 필 · 새 대화) · 최신 AI 답변에만 액션 줄 기본 표시
 */
object ChatTypography {
    const val HEADER_HEIGHT_DP = 52
    const val BODY_SP = 15.5f
    const val LINE_HEIGHT_MULT = 1.58f
    const val LINE_HEIGHT_SP = 24.5f
    const val TURN_GAP_DP = 22
    /** 1.0.115 — 상단 `자동 >` 알약·오버레이와 첫 말풍선(생각 과정 카드)이 겹치지 않게 넉넉히 띄우는 상단 여백 */
    const val TOP_CONTENT_GAP_DP = 28
    /** 1.0.120 — 하단 오버레이(입력창·활성 칩·카드)와 마지막 말풍선·출처 줄 사이 최소 여유 — 칩이 켜져도 절대 가려지지 않게 */
    const val BOTTOM_CONTENT_GAP_DP = 18
    const val READING_MAX_WIDTH_DP = 760
    const val LATEST_ACTIONS_VISIBLE = true
    /** 가장 최신 AI 답변일 때만 액션 줄을 기본으로 펼친다 (이전 메시지는 탭/길게 누르면 펼침) */
    fun actionsVisibleByDefault(isLatestAnswer: Boolean): Boolean = LATEST_ACTIONS_VISIBLE && isLatestAnswer
}

/**
 * 1.0.106 — 고정 상단 바 해체: 화면을 가로지르던 한 줄 유리 바를 없앴다.
 *  화면 양쪽 모서리에 각각 독립된 투명 물방울 원형 버튼만 띄운다 — 가운데는 뻥 뚫려 화면이 끝까지 탁 트인다.
 *   · 왼쪽 모서리: 메뉴
 *   · 오른쪽 모서리: 모델(아이콘만 · 탭하면 모델 선택 메뉴) · 음성 읽기 토글 · ＋ 새 대화
 *  스크롤 속도에 반응하는 유리 바: ±3dp 수직 패럴랙스 · 0.985~1.0 압축 스케일 · 상단 유리 광택 강도가 살아난다.
 */
@Composable
private fun TopBar(
    activity: MainActivity,
    newEnabled: Boolean,
    onMenu: () -> Unit,
    onNew: () -> Unit,
    loggedIn: Boolean = true,
    onLogin: () -> Unit = {},
    backdrop: BackdropBlurState? = null,
    scroll: ScrollVelocityState? = null,
    modifier: Modifier = Modifier,
) {
    val app = activity.app
    val reduceMotion = rememberReduceMotion()
    // 1.0.110 — 스크롤해도 상단 버튼이 움직이거나 줄어들지 않는다: 제자리에 단단히 고정
    val gloss = 1f
    // 1.0.112 — ChatGPT · Claude · Gemini 식 3슬롯 초미니멀 헤더 (52dp)
    //   왼쪽 메뉴 · 가운데 현재 모델/자동 선택 필 · 오른쪽 ＋ 새 대화.
    //   음성 읽기 토글은 헤더에서 빼서 입력창 `+` 메뉴 안으로 깔끔히 옮겼다 (기능 100% 유지).
    Box(
        modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(ChatTypography.HEADER_HEIGHT_DP.dp)
    ) {
        // ── 왼쪽 슬롯 — 메뉴 ──
        GlassIconButton(Glyph.MENU, onMenu, size = 44.dp, iconSize = 19.dp, tint = NexusColors.Text, backdrop = backdrop, borderBoost = gloss, desc = "메뉴", tag = "nox_btn_menu", modifier = Modifier.align(Alignment.CenterStart))
        // ── 가운데 슬롯 — 현재 모델 선택 필 (게스트면 로그인 칩) ──
        Box(Modifier.align(Alignment.Center)) {
            if (loggedIn) ModelChip(activity) else GuestLoginChip(onLogin)
        }
        // ── 오른쪽 슬롯 — ＋ 새 대화 ──
        Row(
            Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(Glyph.PLUS, onNew, size = 44.dp, iconSize = 19.dp, tint = if (newEnabled) NexusColors.Text else NexusColors.Faint, enabled = newEnabled, backdrop = backdrop, borderBoost = gloss, desc = "새 대화", tag = "nox_btn_new_chat")
        }
    }
}

@Composable
private fun GlassIconButton(
    glyph: Glyph,
    onClick: () -> Unit,
    size: Dp = 36.dp,
    iconSize: Dp = 18.dp,
    tint: Color = NexusColors.Text,
    active: Boolean = false,
    enabled: Boolean = true,
    backdrop: BackdropBlurState? = null,
    borderBoost: Float = 1f,
    desc: String = "",
    /** 1.0.119 [B-1] — 접근성 리소스 ID (nox_btn_menu 등) */
    tag: String = "",
    modifier: Modifier = Modifier,
) {
    val src = remember { MutableInteractionSource() }
    val shape = CircleShape
    Box(
        // 1.0.116 — 채팅바와 같은 단일 유리 함수 noxGlassSurface 로 통일 (리플 → 굴절 → 림·스크림)
        modifier.size(size).minimumInteractiveComponentSize()
            .noxGlassSurface(
                shape = shape,
                cornerRadius = size / 2,
                tint = if (active) NexusColors.Mist.copy(alpha = 0.26f) else Color.Transparent,
                borderAlpha = borderBoost,
                backdropOverride = backdrop,
            )
            .then(if (tag.isNotBlank()) Modifier.testTag(tag) else Modifier)
            .then(if (desc.isNotBlank()) Modifier.semantics { contentDescription = desc } else Modifier)
            .liquidPress(src, enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(glyph, if (enabled) tint else NexusColors.Faint, size = iconSize) }
}

/** 1.0.106 — 게스트(로그아웃) 상단 버튼: 글자 없는 투명 물방울 원형 아이콘 (탭하면 로그인 화면으로) */
@Composable
private fun GuestLoginChip(onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    // 1.0.116 — 단일 유리 함수 noxGlassSurface (화면 루트 백드롭 소스를 스스로 읽어 굴절·리플·림을 그린다)
    Box(
        Modifier.size(44.dp).minimumInteractiveComponentSize()
            .noxGlassSurface(CircleShape, cornerRadius = 22.dp)
            .testTag("nox_btn_login")
            .semantics { contentDescription = "로그인 · 회원가입" }
            .liquidPress(src, enabled = true, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { GlyphIcon(Glyph.CLOUD, NexusColors.Mist, size = 19.dp) }
}

@Composable
private fun ChatColumn(
    activity: MainActivity,
    sessionId: Long,
    chat: List<ChatItem>,
    state: AgentState,
    activeModel: String,
    started: Boolean,
    input: String,
    onInput: (String) -> Unit,
    attachments: List<ChatAttachment>,
    onRemoveAttachment: (ChatAttachment) -> Unit,
    onPickAttachment: () -> Unit,
    listening: Boolean,
    agentName: String,
    projectName: String,
    codingMode: Boolean,
    onCodingModeOff: () -> Unit,
    deepThink: Boolean,
    onDeepThinkOff: () -> Unit,
    writingMode: Boolean,
    onWritingModeOff: () -> Unit,
    searchMode: String,
    onSearchModeOff: () -> Unit,
    imageMode: Boolean,
    onImageModeOff: () -> Unit,
    imageRatio: String,
    onImageRatioChange: (String) -> Unit,
    learningMode: Boolean,
    onLearningModeOff: () -> Unit,
    videoMode: Boolean,
    onVideoModeOff: () -> Unit,
    videoAspect: String,
    onVideoAspectChange: (String) -> Unit,
    videoEngine: String,
    usableCount: Int?,
    connected: Boolean,
    loggedIn: Boolean = true,
    send: () -> Unit,
    onCall: () -> Unit,
    onTools: () -> Unit,
    go: (Screen) -> Unit,
    gems: List<AgentGem>,
    activeGem: AgentGem?,
    onSelectGem: (String?) -> Unit,
    replyTarget: ChatItem? = null,
    onReplyChange: (ChatItem?) -> Unit = {},
    localOnly: Boolean = false,
    onContinueLocal: () -> Unit = {},
    onSwitchLocal: () -> Unit = {},
    backdrop: BackdropBlurState? = null,
    scrollVelocity: ScrollVelocityState? = null,
    topInset: Dp = FLOATING_TOP_BAR_SPACE,
) {
    val app = activity.app
    // 1.0.41 — 대화방 전환·새 대화 때 이전 방의 스크롤 상태가 남지 않도록 세션별로 완전히 격리한다
    val listState = androidx.compose.runtime.key(sessionId) {
        rememberLazyListState(initialFirstVisibleItemIndex = chat.lastIndex.coerceAtLeast(0))
    }
    // 1.0.106 — 스크롤 속도 추적 → 상단 바·컴포저의 수직 패럴랙스/압축과 이슬 물방울 흔들림에 전달
    if (scrollVelocity != null) ScrollVelocityTracker(listState, scrollVelocity)
    LaunchedEffect(sessionId) {
        // 세션 전환·재진입: 애니메이션 없이 즉시 현재 대화 위치(맨 아래)로 점프
        if (chat.isNotEmpty()) listState.scrollToItem(chat.lastIndex)
    }
    // 1.0.38 — 새 메시지 도착은 물론, 마지막 메시지에 이미지/동영상 같은 generatedFiles 가 붙어도 바로 맨 아래로 내려간다
    val lastGeneratedCount = chat.lastOrNull()?.generatedFiles?.size ?: 0
    LaunchedEffect(chat.size, lastGeneratedCount) {
        if (chat.isNotEmpty()) listState.animateScrollToItem(chat.lastIndex)
    }

    // 1.0.104 — 스크롤 컨텐츠가 상/하단 플로팅 유리 바 **뒤로** 흐르도록, 목록은 화면 전체를 채우고
    //           오버레이(상단 배지·하단 카드/칩+컴포저)의 실제 높이만큼 contentPadding 을 준다.
    val density = LocalDensity.current
    var topOverlayPx by remember { mutableIntStateOf(0) }
    var bottomOverlayPx by remember { mutableIntStateOf(0) }
    // 1.0.120 — InputBar 위 활성 모드 칩(검색 켜짐·코딩 모드 등) 영역 높이를 따로 잰다
    var abilityChipPx by remember { mutableIntStateOf(0) }
    // 1.0.115 — 상단 모델 필(`자동 >`)·에이전트 배지와 `생각 과정 · 완료` 카드가 겹치던 문제: contentPadding.top 여백을 넉넉히(28dp) 띄운다
    val topPad = topInset + with(density) { topOverlayPx.toDp() } + ChatTypography.TOP_CONTENT_GAP_DP.dp
    // 1.0.120 — 하단 오버레이 높이 + 활성 모드 칩 높이를 contentPadding(bottom) 계산에 정확히 반영하고 여유 패딩(18dp)을 더한다.
    //           어떤 칩이 켜져도 마지막 말풍선·출처 줄이 절대 가려지지 않는다.
    val bottomPad = with(density) { (bottomOverlayPx + abilityChipPx).toDp() } + ChatTypography.BOTTOM_CONTENT_GAP_DP.dp
    // 1.0.120 — 칩이 켜져 하단 여백(bottomPad)이 커졌을 때 목록이 맨 아래를 보고 있었으면
    //           마지막 말풍선·출처 줄이 칩 뒤로 가려지지 않게 맨 아래로 다시 고정한다 (위쪽을 읽는 중이면 건드리지 않는다)
    LaunchedEffect(bottomPad, abilityChipPx, state.running) {
        if (chat.isNotEmpty() && listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == chat.lastIndex) {
            listState.animateScrollToItem(chat.lastIndex)
        }
    }
    // 1.0.120 — 상단 진행 배너(탭 → 펼침)와 하단 상세 TaskProgressCard 가 같은 펼침 상태를 공유한다
    var taskCardExpanded by remember(state.startedAt) { mutableStateOf(true) }
    LaunchedEffect(state.running, state.finishedAt) { if (!state.running) taskCardExpanded = false }

    // 1.0.104 — 전체 화면 Box: ① 스크롤 컨텐츠(전체 화면 · 백드롭 소스) ② 상단 배지 오버레이 ③ 하단 유리 컴포저 오버레이
    Box(Modifier.fillMaxSize()) {
        // ① 장면 레이어 — AmbientBackdrop + 웰컴/스크롤 콘텐츠를 통째로 백드롭 소스로 기록한다.
        //    1.0.108: 배경(AmbientBackdrop)까지 소스에 포함해야 채팅이 없는 홈 첫 화면이나 버튼 위에서도
        //    버튼 가장자리 렌즈가 뒤 배경·로고·글자를 실제로 휘어 보인다. 소스 내부는 재귀 기록을 막기 위해 null 제공.
        if (!started) {
            // 1.0.109 — WelcomeView: 장면 소스(AmbientBackdrop + NOX 로고·시간대 인사말)만 깔끔하게. 로고 주변 기능 버튼 오버레이 제거
                WelcomeView(
                    Modifier.fillMaxSize().padding(top = topInset),
                    listening = listening,
                    busy = state.running || state.chatting,
                    backdrop = backdrop,
                )
        } else {
            Box(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)) {
                // 1.0.126 — 채팅 목록 안 정적 글래스(말풍선·카드)는 경량 모드: 스크롤 중 backdrop 캡처·블러·AGSL 재계산 0
                CompositionLocalProvider(LocalBackdropBlurState provides null, LocalScrollLiteGlass provides true) {
                AmbientBackdrop(busy = state.running || state.chatting, modifier = Modifier.fillMaxSize())
                // 1.0.41 — LazyColumn 전체를 세션 ID 로 key 처리해 이전 채팅방의 animateItem·타이핑(typedChars)·스크롤이 절대 겹치지 않게 한다
                androidx.compose.runtime.key("chat-$sessionId") {
                LazyColumn(
                    state = listState,
                    // 1.0.112 — 장면(AmbientBackdrop + backdropSource)은 풀폭, 읽기 컬럼만 최대 760dp 중앙 정렬한다
                    modifier = Modifier.fillMaxHeight().widthIn(max = ChatTypography.READING_MAX_WIDTH_DP.dp).align(Alignment.TopCenter),
                    // 1.0.112 — ChatGPT·Claude·Gemini 식 읽기 컬럼: 턴 사이 여백 22dp
                    contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = topPad, bottom = bottomPad),
                    verticalArrangement = Arrangement.spacedBy(ChatTypography.TURN_GAP_DP.dp),
                ) {
                    // 1.0.61 — key 에 인덱스(i)·time 을 넣지 않고 메시지 고유 ID 로만 고정한다.
                    //          삭제·재전송으로 순서가 바뀌거나 time 이 갱신될 때 Compose 가 새 항목으로 오인해
                    //          animateItem 배치가 꼬이고 말풍선이 플로팅 아이콘처럼 남던 문제를 없앤다.
                    itemsIndexed(chat, key = { _, it -> "${sessionId}_${it.id}" }, contentType = { _, _ -> "chat-bubble" }) { idx, item ->
                        // 1.0.103 — 방금 도착한 말풍선만 페이드 + 12dp 상승 + 0.98→1 스프링으로 부드럽게 등장
                        val freshEntry = remember(item.id) { System.currentTimeMillis() - item.time < 2500 }
                        Box(
                            Modifier
                                .then(if (freshEntry) Modifier.messageEnterMotion(item.id) else Modifier)
                                .animateItem(fadeInSpec = tween(260, easing = NexusMotion.EaseOut), placementSpec = NexusMotion.easeOut(260))
                        ) {
                            Bubble(
                                item = item,
                                agentName = agentName,
                                go = go,
                                canRegenerate = !state.running && idx == chat.lastIndex && item.role == Role.NEXUS,
                                onRegenerate = { app.agent.regenerate() },
                                allowTyping = idx == chat.lastIndex,
                                onReply = { onReplyChange(item) },
                                onReact = { e -> app.agent.toggleReaction(idx, e) },
                                // 1.0.61 — 인덱스 밀림에 취약한 app.agent.resendFailed(idx) / app.agent.deleteFailed(idx) 대신 ID 기준 호출
                                onResend = if (item.role == Role.USER && item.sendFailed) ({
                                    if (!app.agent.resendFailedById(item.id) && app.router.isOffline()) android.widget.Toast.makeText(app, OfflineChatPolicy.STILL_OFFLINE, android.widget.Toast.LENGTH_SHORT).show()
                                }) else null,
                                onDeleteFailed = if (item.role == Role.USER && item.sendFailed) ({ app.agent.deleteFailedById(item.id) }) else null,
                                // 1.0.97 — 이 말풍선이 속한 대화방을 아티팩트 뷰어에 넘겨 수정 요청이 다른 방으로 새지 않게 한다
                                sessionId = sessionId,
                                // 1.0.112 — 가장 최신 AI 답변에만 액션 줄을 기본 표시한다
                                isLatestAnswer = item.role == Role.NEXUS && idx == chat.lastIndex,
                            )
                        }
                    }
                    // 1.0.47 — 실시간 SSE 스트리밍 말풍선: 첫 토큰 도착 즉시 타이핑(1500타 수준), 음성 동기화 시 말한 만큼만 흘러나온다
                    if (state.streamText.isNotBlank()) {
                        item(key = "stream-bubble-$sessionId") {
                            Box(Modifier.fillMaxWidth().messageEnterMotion("stream-$sessionId")) {
                                StreamingBubble(agentName = agentName, state = state)
                            }
                        }
                    }
                    // 1.0.36 — 응답을 생성·전송하는 동안 점 3개가 통통 튀는 '입력 중…' 말풍선
                    val showTyping = (state.typing || (state.running && state.chatting && !state.coding && !state.deepThink)) && state.streamText.isBlank()
                    if (showTyping) {
                        item(key = "typing-bubble-$sessionId") { TypingIndicatorBubble() }
                    }
                }
                }
                }
            }
        }

        // 1.0.111 — 피클식 상·하단 Scroll Edge Blur Fade: 스크롤 글자가 상단 버튼·하단 InputBar 뒤로 부드럽게 녹아든다.
        //           pointerInput/clickable 이 없는 장식 레이어라 터치는 그대로 아래 스크롤·버튼으로 통과한다.
        if (started) {
            ScrollEdgeFade(
                ScrollEdge.TOP,
                Modifier.fillMaxWidth().align(Alignment.TopCenter).height(LiquidGlassTokens.SCROLL_EDGE_FADE_TOP),
            )
            ScrollEdgeFade(
                ScrollEdge.BOTTOM,
                Modifier.fillMaxWidth().align(Alignment.BottomCenter).height(LiquidGlassTokens.SCROLL_EDGE_FADE_BOTTOM),
            )
        }

        // ② 상단 배지 오버레이 — 플로팅 유리 바 바로 아래에 떠 있는다(목록은 그 밑으로 흐른다)
        Column(
            // 1.0.112 — 오버레이 UI(에이전트 배지·카드·컴포저)는 읽기 컬럼과 같은 최대 760dp 중앙 정렬
            Modifier.widthIn(max = ChatTypography.READING_MAX_WIDTH_DP.dp).fillMaxWidth().align(Alignment.TopCenter).padding(top = topInset + 6.dp)
                .onSizeChanged { topOverlayPx = it.height }
        ) {
            // 1.0.25 — 채팅 상단 헤더: 현재 활성 에이전트 이름 배지 (클릭하면 전환·해제)
            // 1.0.66 — 에이전트(Gem)는 계정 귀속 기능이라 게스트(로그아웃) 상태에서는 숨긴다
            if (loggedIn) GemHeaderRow(gems = gems, activeGem = activeGem, running = state.running, onSelect = onSelectGem, onManage = { go(Screen.AGENT) })
            // 1.0.45 — 로컬 AI 전용(오프라인) 대화방 배지
            if (localOnly) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Cyan.copy(alpha = 0.14f))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlyphIcon(Glyph.CLOUD, NexusColors.Cyan, size = 12.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(OfflineChatPolicy.LOCAL_CHAT_BADGE, color = NexusColors.Cyan, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("인터넷이 끊겨도 로컬 AI로만 답해요", color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            // 1.0.120 — 상단 얇은 한 줄 진행 배너: 실행 중인 [단계 N/M] … · 메모 K건 (탭하면 하단 상세 TaskProgressCard 펼침)
            val activeBannerStep = state.checklist.firstOrNull { it.status == StepStatus.ACTIVE }
            if (state.running && activeBannerStep != null) {
                ProgressBanner(
                    text = TaskProgressUi.bannerText(activeBannerStep.id, state.checklist.size, activeBannerStep.title, state.notesCount),
                    onClick = { taskCardExpanded = true },
                )
            }
        }

        // ③ 하단 오버레이 — 안내·카드·칩 + 플로팅 유리 컴포저(뒤로 지나가는 메시지를 실제 블러로 비춘다)
        // 1.0.110 — Column 전체에 깔던 직사각형 drawBehind 스크림을 제거했다: 둥근 캡슐 모서리 바깥으로 검은 사각형이
        //   튀어나오던 원인이었다. 대비는 캡슐 모양대로 클립되는 liquidGlass 자체의 가독성 보호 스크림이 맡는다.
        Column(
            // 1.0.112 — 하단 컴포저 오버레이도 읽기 컬럼과 같은 최대 760dp 중앙 정렬
            Modifier.widthIn(max = ChatTypography.READING_MAX_WIDTH_DP.dp).fillMaxWidth().align(Alignment.BottomCenter)
                .onSizeChanged { bottomOverlayPx = it.height }
        ) {
        // 연결·키 안내는 입력창 바로 위 한 줄로만 조용히
        val notice = when {
            // 1.0.66 — 게스트(로그아웃) 상태: 모델·키 설정 대신 로그인/회원가입으로 안내
            !loggedIn -> "로그인하면 AI 대화를 시작할 수 있어요" to Screen.CLOUD
            usableCount == 0 -> "AI 키를 넣어 주세요" to Screen.MODELS
            !connected -> "화면 제어 권한을 켜 주세요" to Screen.DEVICE
            else -> null
        }
        if (notice != null && !state.running) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp)
                    .clip(RoundedCornerShape(50)).bouncyClick { go(notice.second) }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.SPARKLE, NexusColors.Amber, size = 13.dp)
                Spacer(Modifier.width(6.dp))
                Text(notice.first, color = NexusColors.Amber.copy(alpha = 0.9f), fontSize = 12.sp)
                GlyphIcon(Glyph.CHEVRON, NexusColors.Amber.copy(alpha = 0.9f), size = 12.dp)
            }
        }

        // 작업 카드: 실행 중엔 펼쳐지고, 끝나면 접혀서 남는다 (누르면 다시 펼침)
        val showDepth = state.deepThink && state.deepSteps.isNotEmpty()
        val showCoding = state.coding && state.codingSteps.isNotEmpty()
        // 1.0.53 — 사고과정(요청 정리·추론·단계) 카드는 복잡한 작업(코딩·깊게 생각하기·자료조사·화면 조작·다단계 도구)일 때만 보여 준다
        val showThought = ThoughtPolicy.fromState(state)
        val showTaskCard = showThought && (showDepth || showCoding || state.research || state.screenControl ||
            (!state.chatting && (state.running || state.steps.isNotEmpty() || state.requestSummary.isNotBlank())))
        AnimatedVisibility(
            visible = showTaskCard,
            enter = fadeIn(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)) + expandVertically(NexusMotion.appleSpring()),
            exit = fadeOut(tween(200, easing = NexusMotion.AppleEase)) + shrinkVertically(NexusMotion.appleSpring()),
        ) {
            TaskProgressCard(state, activeModel, expanded = taskCardExpanded, onExpandedChange = { taskCardExpanded = it }) { app.agent.stop() }
        }

        // 실패했을 때: 다시 시도 (입력은 지우지 않는다)
        if (!state.running && state.lastStatus == "failed" && state.finishedAt > 0) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // 1.0.99 — 실패 원인을 숨기지 않고 한 줄로 보여 준다 (오프라인 상태·요청 시간 초과·API 한도 초과(429) 등)
                val failureLine = if (state.lastFailureCause.isBlank()) "응답을 받지 못했어요" else "응답을 받지 못했어요 · ${state.lastFailureCause}"
                Text(failureLine, color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                        .bouncyClick { app.agent.regenerate() }.padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.REFRESH, NexusColors.Mist, size = 12.dp)
                    Spacer(Modifier.width(5.dp))
                    Text("다시 시도", color = NexusColors.Mist, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // 1.0.42 — 켜진 채팅 능력 칩을 한 영역에 모두 나란히 표시한다 (중복 선택 시 여러 칩이 함께 보임)
        val chatAbilityOn = codingMode || deepThink || writingMode || searchMode == "search" || searchMode == "deep" || learningMode
        if (chatAbilityOn) {
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp)
                    .onSizeChanged { abilityChipPx = it.height },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (codingMode) ActiveAbilityChip(Glyph.CODE, "코딩 모드") { onCodingModeOff() }
                if (deepThink) ActiveAbilityChip(Glyph.DEEP, "깊게 생각하기") { onDeepThinkOff() }
                if (writingMode) ActiveAbilityChip(Glyph.PENCIL, "글쓰기 켜짐") { onWritingModeOff() }
                if (searchMode == "search") ActiveAbilityChip(Glyph.SEARCH, "검색 켜짐") { onSearchModeOff() }
                if (searchMode == "deep") ActiveAbilityChip(Glyph.RESEARCH, "심층리서치 켜짐") { onSearchModeOff() }
                if (learningMode) ActiveAbilityChip(Glyph.BOOK, "학습 켜짐", NexusColors.Amber) { onLearningModeOff() }
            }
        }

        // 1.0.35 — 이미지 만들기 활성 모드 배지 (+ 옆에 컴팩트 비율 선택 칩 1:1·16:9·9:16·4:3)
        if (imageMode) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp).animateContentSize(NexusMotion.springSnappy()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                        .padding(start = 11.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.PHOTO, NexusColors.Mist, size = 12.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("이미지 만들기 켜짐", color = NexusColors.Text, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(3.dp))
                    Box(
                        Modifier.size(20.dp).clip(CircleShape).bouncyClick { onImageModeOff() },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.CLOSE, NexusColors.Dim, size = 10.dp) }
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Settings.IMAGE_QUICK_RATIOS.forEach { r ->
                        CompactRatioChip(r, imageRatio == r) { onImageRatioChange(r) }
                    }
                }
            }
        }

        // 1.0.36 — 동영상 만들기 활성 모드 배지 + 컴팩트 비율/엔진 안내
        if (videoMode) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp).animateContentSize(NexusMotion.springSnappy()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                        .padding(start = 11.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.VIDEO, NexusColors.Violet, size = 12.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("동영상 만들기 켜짐", color = NexusColors.Text, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(3.dp))
                    Box(
                        Modifier.size(20.dp).clip(CircleShape).bouncyClick { onVideoModeOff() },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.CLOSE, NexusColors.Dim, size = 10.dp) }
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Settings.VIDEO_QUICK_ASPECTS.forEach { r ->
                        CompactRatioChip(r, videoAspect == r) { onVideoAspectChange(r) }
                    }
                    Text(VideoRouting.engineLabel(videoEngine), color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1)
                }
            }
        }

        if (projectName.isNotBlank()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 3.dp)) {
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2).padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.PROJECT, NexusColors.Mist, size = 12.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("프로젝트 · $projectName", color = NexusColors.Text, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        // 1.0.36 — 첨부 파일 칩(오른쪽 로 즉시 삭제)을 이미지·동영상 화면과 공유한다
        AttachmentChipRow(
            attachments = attachments,
            onRemove = onRemoveAttachment,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 3.dp),
        )

        // 1.0.43 — 인용 답장 미리보기 바 (입력창 바로 위 · 로 취소)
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
                    Text("${if (rep.role == Role.USER) "나" else agentName}에게 답장", color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(rep.text.replace("\n", " ").take(80), color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Box(
                    Modifier.size(28.dp).clip(CircleShape).bouncyClick { onReplyChange(null) },
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(Glyph.CLOSE, NexusColors.Dim, size = 11.dp) }
            }
        }

        // 1.0.45 — 인터넷이 끊겨 보낸 메시지가 있으면: 오프라인 안내 + [로컬 AI 새 채팅으로 전환]
        val hasFailedSend = chat.any { it.sendFailed }
        val netOnline by app.router.online.collectAsState()
        // 1.0.52 — 다시 연결되면 같은 자리에서 바로 보낼 수 있게 한다
        if (hasFailedSend && !localOnly && !state.running && netOnline) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel2)
                    .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(OfflineChatPolicy.ONLINE_AGAIN, Modifier.weight(1f), color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Row(
                    Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Mist)
                        // 1.0.61 — 가장 최근 실패 말풍선을 ID 로 재전송
                        .bouncyClick { chat.lastOrNull { it.sendFailed }?.let { app.agent.resendFailedById(it.id) } }.padding(horizontal = 11.dp, vertical = 7.dp),
                ) { Text(OfflineChatPolicy.SEND_AGAIN, color = NexusColors.Bg, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1) }
            }
        }
        if (hasFailedSend && !localOnly && !state.running && !netOnline) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel2)
                    .border(0.6.dp, NexusColors.Amber.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
                    .padding(start = 12.dp, end = 8.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.CLOUD, NexusColors.Amber, size = 16.dp)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text("${OfflineChatPolicy.OFFLINE_TITLE}", color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    Text(OfflineChatPolicy.OFFLINE_QUESTION, color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp)
                    Spacer(Modifier.height(7.dp))
                    // 1.0.93 — 기본은 현재 대화를 그대로 이어 로컬 AI로 답하기, 원하면 새 로컬 대화로 분리
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(NexusColors.Mist)
                            .bouncyClick { onContinueLocal() }.padding(horizontal = 11.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Text(OfflineChatPolicy.CONTINUE_LOCAL_LABEL, color = NexusColors.Bg, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.height(5.dp))
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel)
                            .bouncyClick { onSwitchLocal() }.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(OfflineChatPolicy.SWITCH_LOCAL_LABEL, color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }

        InputBar(
            input = input,
            onInput = onInput,
            placeholder = when {
                // 1.0.106 — 글 최소화: 아주 짧은 한마디 (“‘말 걸기” 수준)
                listening -> "듣고 있어"
                state.running -> "…"
                localOnly -> "말 걸기"
                else -> "말 걸기"
                // 기존 안내 상수는 호환용으로 유지 — ForceDeviceCommand.PLACEHOLDER_HINT
            },
            running = state.running,
            allowSendWhileRunning = state.chatting,
            listening = listening,
            onSend = send,
            onStop = { app.agent.stop() },
            onStopListening = { activity.stopListening() },
            onCall = onCall,
            onTools = onTools,
            backdrop = backdrop,
            scroll = scrollVelocity,
        )
        }
    }
}

/** 1.0.25 — 채팅 상단 에이전트(Gem) 배지: 현재 활성 에이전트 이름·켜진 권한 · 클릭하면 전환/해제 */
@Composable
private fun GemHeaderRow(
    gems: List<AgentGem>,
    activeGem: AgentGem?,
    running: Boolean,
    onSelect: (String?) -> Unit,
    onManage: () -> Unit,
) {
    if (gems.isEmpty() && activeGem == null) return
    var open by remember { mutableStateOf(false) }
    // 1.0.129 — 상단 `에이전트 · 일정 비서 ⌄` 알약과 권한 설명 텍스트가 겹치던 문제 수리:
    //  Row + Arrangement.spacedBy(8.dp) 로 항상 8dp 간격을 보장하고, 알약 제목은 폭을 제한해 말줄임,
    //  권한 설명은 weight(1f) + maxLines=1 + Ellipsis 로 좁은 화면에서도 서로 절대 겹치지 않는다.
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box {
            Row(
                Modifier.clip(RoundedCornerShape(50))
                    .background(if (activeGem != null) NexusColors.Panel2 else Color.Transparent)
                    .bouncyClick(enabled = !running) { open = true }
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.AGENT, if (activeGem != null) NexusColors.Mist else NexusColors.Faint, size = 13.dp)
                Spacer(Modifier.width(6.dp))
                Text(
                    if (activeGem != null) "에이전트 · ${activeGem.name}" else "에이전트 선택",
                    color = if (activeGem != null) NexusColors.Text else NexusColors.Dim,
                    fontSize = 12.sp, fontWeight = if (activeGem != null) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp),
                )
                Spacer(Modifier.width(3.dp))
                GlyphIcon(Glyph.DOWN, NexusColors.Faint, size = 11.dp)
            }
            DropdownMenu(
                expanded = open, onDismissRequest = { open = false },
                shape = RoundedCornerShape(16.dp), containerColor = NexusColors.Panel,
            ) {
                DropdownMenuItem(
                    text = {
                        Column {
                            Text("해제 (기본 NOX)", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("에이전트 역할 없이 일반 대화", fontSize = 11.sp, color = NexusColors.Dim)
                        }
                    },
                    trailingIcon = { if (activeGem == null) GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 15.dp) },
                    onClick = { onSelect(null); open = false },
                )
                gems.forEach { g ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(g.name, fontSize = 14.sp)
                                if (g.description.isNotBlank()) Text(g.description.take(44), fontSize = 11.sp, color = NexusColors.Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                        trailingIcon = { if (activeGem?.id == g.id) GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 15.dp) },
                        onClick = { onSelect(g.id); open = false },
                    )
                }
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(NexusColors.Hairline))
                DropdownMenuItem(
                    text = { Text("에이전트 만들기 · 편집", fontSize = 13.sp, color = NexusColors.Dim) },
                    onClick = { open = false; onManage() },
                )
            }
        }
        if (activeGem != null) {
            val labels = activeGem.permissions.enabledLabels()
            Text(
                if (labels.isEmpty()) "권한 없음" else labels.joinToString(" · "),
                color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(start = 2.dp),
            )
        }
    }
}

/**
 * 1.0.109 — 홈 첫 화면: 투명 유리 원형 렌즈 프레임 안의 선명한 NOX 로고 + 원래 시간대별 인사말.
 *  - ① 장면 레이어(backdropSource) — 전체 화면 AmbientBackdrop + 투명 유리 원형 렌즈 프레임 안의 선명한 NOX 로고([NoxLogoMark]) + 시간대별 인사말([Greetings.pickRandom] · 타자 모션 · 듣는 중에는 "듣고 있어")
 *  - ② 로고 주변에 펼쳐 놓았던 기능 버튼 오버레이([DewActionButton] 5개)는 1.0.109에서 완전히 제거해 깔끔하고 고급스러운 첫 화면만 남긴다.
 *  - 화면 가장자리에 그리던 가짜 물방울 그림은 1.0.108에서 완전히 제거했다.
 *  - 순차 물결 진입: 로고(0.85→1 + -16dp→0) → 인사말(70ms 딜레이 · 20dp→0)
 */
@Composable
private fun WelcomeView(
    modifier: Modifier = Modifier,
    listening: Boolean = false,
    busy: Boolean = false,
    backdrop: BackdropBlurState? = null,
) {
    val palette = liquidGlassPalette(NexusColors.isDark)
    val reduce = rememberReduceMotion()
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    // 1.0.108 — 로고 스프링 드롭인: 0.85→1.0 + -16dp→0 + 페이드
    val orbScale by animateFloatAsState(
        if (entered) 1f else 0.85f,
        NexusMotion.springBouncy(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow),
        label = "orbEnterScale",
    )
    val orbDrop by animateFloatAsState(
        if (entered) 0f else -LiquidGlassTokens.HOME_ORB_DROP_DP,
        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "orbEnterDrop",
    )
    val orbAlpha by animateFloatAsState(if (entered) 1f else 0f, tween(420, easing = NexusMotion.EaseOut), label = "orbEnterAlpha")
    // 1.0.108 — 은은한 호흡 스케일: 로고가 살아 있는 듯 1.0 ↔ 1.03 으로 부드럽게 숨 쉰다 (Reduce Motion 이면 정지)
    val breath = rememberInfiniteTransition(label = "logoBreath")
    val breathT by breath.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "logoBreathT",
    )
    // 1.0.125 — GPU 렉 박멸: 로고 호흡을 LOGO_BREATH_STEPS 칸으로 양자화한 값만 읽어 약 186ms 마다 1회만 재그리기
    //           (기존에는 매 프레임 60fps 로 배경 레이어를 다시 기록하고 유리 표면을 다시 그렸다)
    val breathQ by remember { derivedStateOf { quantizeAmbientPhase(breathT, LOGO_BREATH_STEPS) } }
    val breathe = if (reduce) 1f else 1f + 0.03f * breathQ
    // 1.0.109 — 고정 인사말을 삭제하고 1.0.106 이전(1.0.105)의 원래 시간대별 인사말 로직을 그대로 복원한다.
    //   hour 에 맞춰 Greetings.pickRandom 이 늦은 밤/아침/낮/저녁 풀에서 매번 다른 인사말을 고르고 타자 모션으로 나타난다.
    val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    val greeting = remember(hour) { Greetings.pickRandom(hour) }
    var typed by remember(greeting) { mutableIntStateOf(0) }
    LaunchedEffect(greeting, reduce) {
        typed = 0
        if (reduce) {
            typed = greeting.length
            return@LaunchedEffect
        }
        delay(240)
        while (typed < greeting.length) {
            typed++
            delay(Greetings.TYPEWRITER_INTERVAL_MS)
        }
    }
    // 1.0.106 — 인사말 등장: 70ms 딜레이 · 페이드 + 20dp→0
    var titleShown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (reduce) titleShown = true else { delay(LiquidGlassTokens.HOME_TITLE_DELAY_MS); titleShown = true }
    }
    val titleAlpha by animateFloatAsState(if (titleShown) 1f else 0f, tween(300, easing = NexusMotion.EaseOut), label = "titleEnterAlpha")
    val titleLift by animateFloatAsState(
        if (titleShown) 0f else LiquidGlassTokens.HOME_TITLE_LIFT_DP,
        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "titleEnterLift",
    )
    Box(Modifier.fillMaxSize()) {
        // ① 장면 레이어 — AmbientBackdrop + NOX 로고 + 인사말을 통째로 백드롭 소스로 기록한다.
        //    기록 중인 장면 안의 버튼은 자기 자신을 굴절시킬 수 없으므로 LocalBackdropBlurState 를 null 로 덮는다.
        Box(Modifier.fillMaxSize().then(if (backdrop != null) Modifier.backdropSource(backdrop) else Modifier)) {
            CompositionLocalProvider(LocalBackdropBlurState provides null, LocalScrollLiteGlass provides true) {
                AmbientBackdrop(busy = busy, modifier = Modifier.fillMaxSize())
                Column(
                    modifier.padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    // 1) 투명 유리 원형 렌즈 프레임 안의 선명한 NOX 로고 (출렁이는 장식 물방울 오브 대체)
                    Box(Modifier.size(300.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(188.dp).graphicsLayer {
                                scaleX = orbScale * breathe
                                scaleY = orbScale * breathe
                                translationY = orbDrop.dp.toPx()
                                alpha = orbAlpha
                            }.noxGlassSurface(CircleShape, borderAlpha = 1.2f),
                            contentAlignment = Alignment.Center,
                        ) {
                            NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    // 2) 1.0.109 — 원래 시간대별 인사말(타자 모션) 복원 · 듣는 중에는 "듣고 있어"
                    val greetingLine = if (listening) "듣고 있어" else greeting.take(typed) + if (typed < greeting.length) "▍" else ""
                    Text(
                        greetingLine,
                        color = palette.textSecondary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        letterSpacing = (-0.2).sp,
                        lineHeight = 24.sp,
                        modifier = Modifier.widthIn(max = 320.dp).graphicsLayer {
                            alpha = titleAlpha
                            translationY = titleLift.dp.toPx()
                        },
                    )
                }
            }
        }
    }
}

/** 1.0.108 — 홈 물방울 아이콘 버튼: 뒤 장면(AmbientBackdrop+NOX 로고+글자)을 자기 원형 모양대로 실제 굴절(AGSL)시키는 투명 물방울 렌즈 + 큰 벡터 아이콘 + 2자 라벨 */
@Composable
private fun DewActionButton(
    action: HomeDewAction,
    index: Int,
    onAction: (HomeDewAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduce = rememberReduceMotion()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (reduce) shown = true else {
            delay(LiquidGlassTokens.HOME_CAPSULE_BASE_DELAY_MS + index * LiquidGlassTokens.HOME_CAPSULE_STAGGER_MS)
            shown = true
        }
    }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(240, easing = NexusMotion.EaseOut), label = "dewActionAlpha")
    val lift by animateFloatAsState(
        if (shown) 0f else LiquidGlassTokens.HOME_CAPSULE_LIFT_DP,
        spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "dewActionLift",
    )
    val src = remember { MutableInteractionSource() }
    Column(
        modifier.graphicsLayer {
            this.alpha = alpha
            translationY = lift.dp.toPx()
        }.semantics { contentDescription = action.description },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(52.dp)
                .noxGlassSurface(CircleShape, cornerRadius = 26.dp)
                .liquidPress(src, enabled = true, onClick = { onAction(action) }),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(action.glyph, NexusColors.Text, size = 22.dp) }
        Spacer(Modifier.height(4.dp))
        Text(action.label, color = NexusColors.Faint, fontSize = 10.sp, letterSpacing = 0.1.sp, maxLines = 1)
    }
}

/** 1.0.38 — NOX 로고 마크 (런처 아이콘 전경의 둥근 육각 심볼) */
@Composable
fun NoxLogoMark(modifier: Modifier = Modifier, tint: Color = NexusColors.Mist) {
    Image(
        painter = painterResource(R.drawable.ic_launcher_foreground),
        contentDescription = "NOX",
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier,
    )
}

/**
 * 1.0.38 — AI 답변 헤더의 NOX 로고.
 * 답변이 타자로 찍히는 동안(typing=true) 부드럽게 계속 굴러가고, 끝나면 가까운 한 바퀴로 매끄럽게 멈춘다.
 */
@Composable
fun NoxTypingLogo(typing: Boolean, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    val spin = remember { Animatable(0f) }
    LaunchedEffect(typing) {
        if (typing) {
            spin.snapTo(0f)
            while (true) {
                spin.animateTo(360f, tween(720, easing = LinearEasing))
                spin.snapTo(0f)
            }
        } else if (spin.value > 0f) {
            // 진행 중이던 회전을 한 바퀴 마저 돌려 제자리(360° ≡ 0°)에서 부드럽게 멈춘다
            spin.animateTo(360f, tween(240, easing = NexusMotion.EaseOut))
            spin.snapTo(0f)
        }
    }
    Box(
        modifier.size(size).graphicsLayer { rotationZ = spin.value },
        contentAlignment = Alignment.Center,
    ) {
        NoxLogoMark(Modifier.fillMaxSize(), tint = if (typing) NexusColors.Mist else NexusColors.Faint)
    }
}

/**
 * 1.0.49 — 타이핑 글자 수 단조 증가 헬퍼 (순수 함수 · 단위 테스트 대상).
 * 이미 나온 글자가 뒤로 돌아가거나 0 으로 초기화(“썼다 지워졌다”)되지 않게 항상 큰 값을 유지한다.
 */
internal fun monotonicTyped(current: Int, target: Int, max: Int = Int.MAX_VALUE): Int =
    maxOf(current, target.coerceAtMost(max.coerceAtLeast(0))).coerceAtLeast(0)

/** 1.0.49 — 타이핑이 끝난 말풍선 키(메시지 id+시각). 스크롤·리컴포지션 후에도 다시 타이핑하지 않는다 */
internal val finishedTyping: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

/** 1.0.49 — 음성 재생이 시작될 때까지 말풍선이 타이핑을 잠깐 기다리는 최대 시간 (이후엔 일반 타자 폴백) */
internal const val VOICE_SYNC_WAIT_MS = 5_000L

/**
 * 1.0.49 — 실시간 스트리밍 말풍선.
 *  - 음성이 꺼져 있으면 스트리밍으로 도착한 글자를 바로 전부(1500타 수준) 보여 준다.
 *  - 음성이 켜져 있으면 **실제 스피커에서 소리가 나온 만큼**([speaker.speechStartedAt] · [speaker.spokenChars])만
 *    화면 본문([display]) 글자에 비율 매핑해 보여 준다. 소리가 아직 안 나왔으면 `…▍` 로 기다려,
 *    다운로드·합성 대기 중에 글자가 먼저 흘러나가는 싱크 오차를 막는다.
 */
@Composable
private fun StreamingBubble(agentName: String, state: AgentState) {
    // 1.0.53 (zip 1.0.52 StreamText 이식) — 아직 닫히지 않은 코드·리치 블록·표 기호는 감추고 만드는 중인 것만 알린다
    val streamView = remember(state.streamText) { com.nexus.agent.agent.StreamText.view(state.streamText) }
    val display = streamView.text
    val appCtx = LocalContext.current.applicationContext as? com.nexus.agent.NexusApp
    val zeroLongFlow = remember { MutableStateFlow(0L) }
    val zeroIntFlow = remember { MutableStateFlow(0) }
    val zeroIntFlow2 = remember { MutableStateFlow(0) }
    val speechStartAt by (appCtx?.speaker?.speechStartedAt ?: zeroLongFlow).collectAsState()
    val spokenChars by (appCtx?.speaker?.spokenChars ?: zeroIntFlow).collectAsState()
    val speechTotal by (appCtx?.speaker?.speechTotalChars ?: zeroIntFlow2).collectAsState()
    // 1.0.53 — 음성 읽기가 꺼져 있으면 스트리밍 말풍선은 들어오는 대로 즉시 표시 (음성 대기 없음)
    val voiceOn = state.streamVoice && (appCtx?.settings?.voiceFeedback != "off")
    val speakingNow = speechStartAt > 0L || spokenChars > 0
    val shown = when {
        !voiceOn -> display
        !speakingNow -> "" // 아직 실제 소리가 시작되지 않았으면 글자를 먼저 보여 주지 않는다
        else -> com.nexus.agent.voice.LiveSpeech.visibleBySpoken(display, spokenChars, speechTotal)
    }
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            NoxTypingLogo(typing = true, size = 15.dp)
            Spacer(Modifier.width(5.dp))
            Text(agentName, color = NexusColors.Faint, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.05).sp, maxLines = 1)
            if (state.streamModel.isNotBlank()) {
                Text("  ${state.streamModel}", color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
            // 1.0.53 — 쓰는 중인 블록(코드 N줄 · 위젯 만드는 중 등)을 흐리게 알린다
            if (streamView.pending.isNotBlank()) {
                Spacer(Modifier.width(6.dp))
                Text(streamView.pending, color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1)
            }
            if (voiceOn && speakingNow) {
                Spacer(Modifier.width(6.dp))
                Text("말하는 중", color = NexusColors.Mist, fontSize = 10.5.sp, maxLines = 1)
            }
        }
        Spacer(Modifier.height(5.dp))
        SelectionContainer {
            Text(
                (if (shown.isEmpty()) "…" else shown) + "▍",
                color = NexusColors.Text.copy(alpha = 0.95f),
                fontSize = ChatTypography.BODY_SP.sp,
                lineHeight = ChatTypography.LINE_HEIGHT_SP.sp,
                letterSpacing = (-0.1).sp,
            )
        }
    }
}

@Composable
fun Bubble(
    item: ChatItem,
    agentName: String,
    go: (Screen) -> Unit,
    canRegenerate: Boolean,
    onRegenerate: () -> Unit,
    allowTyping: Boolean = true,
    onReply: (() -> Unit)? = null,
    onReact: ((String) -> Unit)? = null,
    onResend: (() -> Unit)? = null,
    onDeleteFailed: (() -> Unit)? = null,
    /** 1.0.97 — 이 말풍선이 속한 대화방 id (아티팩트 수정 요청 라우팅용) */
    sessionId: Long? = null,
    /** 1.0.112 — 가장 최신 AI 답변인가 (이 말풍선에만 액션 줄을 기본 표시하고, 이전 메시지는 탭/길게 누를 때 펼친다) */
    isLatestAnswer: Boolean = false,
) {
    val fresh = remember { System.currentTimeMillis() - item.time < 2500 }
    val vis = remember { MutableTransitionState(!fresh).apply { targetState = true } }
    val context = LocalContext.current
    // 1.0.45 — 카톡식 읽음 표시: `1` → (AI 가 읽으면) `방금 읽음` → 8초 뒤 사라짐
    var nowMs by remember(item.time) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(item.unreadCount, item.justReadAt, item.sendFailed) {
        nowMs = System.currentTimeMillis()
        if (!item.sendFailed && item.unreadCount == 0 && item.justReadAt > 0L) {
            while (System.currentTimeMillis() - item.justReadAt <= ReadReceipts.JUST_READ_WINDOW_MS) {
                delay(500L)
                nowMs = System.currentTimeMillis()
            }
        }
    }
    val receipt = ReadReceipts.bubbleLabel(item.unreadCount, item.justReadAt, nowMs, sendFailed = item.sendFailed)
    // 1.0.43 — 혹시 남아 있는 표정·기분 태그를 화면 표시 직전에 한 번 더 확실히 지운다
    val displaySource = remember(item.text) { Prompt.stripMoodTags(item.text) }
    var pickerOpen by remember { mutableStateOf(false) }
    // 1.0.112 — 말풍선 밑 액션 줄은 기본 숨김: 탭하거나 길게 누르면 부드럽게 펼쳐진다 (최신 AI 답변만 기본 표시)
    var actionsExpanded by remember(item.id) { mutableStateOf(false) }
    val noRipple = remember { MutableInteractionSource() }
    AnimatedVisibility(
        visibleState = vis,
        // 1.0.38 — 말풍선 등장도 탄성 스프링(MediumBouncy)으로 톡 튀어 오르게
        enter = fadeIn(NexusMotion.easeOut(260)) +
            slideInVertically(NexusMotion.springLowBouncy()) { it / 3 } +
            scaleIn(NexusMotion.springBouncy(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow), initialScale = 0.9f, transformOrigin = TransformOrigin(if (item.role == Role.USER) 1f else 0f, 1f)),
    ) {
        when (item.role) {
            Role.USER -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Column(horizontalAlignment = Alignment.End) {
                    // 1.0.46 — 카톡처럼 말풍선 바닥 라인에 맞춰 왼쪽 하단에 `1`·`방금 읽음` + 전송 시각을 나란히 둔다
                    //          (답장·반응 버튼을 같은 세로줄에 쌓지 않아 `1` 이 말풍선 위 허공에 붕 뜨지 않는다)
                    Row(verticalAlignment = Alignment.Bottom) {
                        Row(
                            verticalAlignment = Alignment.Bottom,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(end = 6.dp, bottom = 2.dp),
                        ) {
                            if (item.sendFailed) {
                                Text("!", color = NexusColors.Red, fontSize = 13.sp, lineHeight = 13.sp, fontWeight = FontWeight.Bold)
                            } else if (receipt != null) {
                                Text(
                                    receipt,
                                    color = if (ReadReceipts.isUnreadLabel(item.unreadCount)) NexusColors.Amber else NexusColors.Faint,
                                    fontSize = 10.5.sp,
                                    lineHeight = 13.sp,
                                    fontWeight = if (ReadReceipts.isUnreadLabel(item.unreadCount)) FontWeight.Bold else FontWeight.Normal,
                                )
                            }
                            Text(formatChatTime(item.time), color = NexusColors.Faint, fontSize = 10.5.sp, lineHeight = 13.sp)
                        }
                        // 1.0.104 — Apple Messages + AI 앱 감성: Apple Blue → Violet(#5E5CE6) 그라데이션 + 상단 유리 스펙큘러 하이라이트 + 22dp 라운드(우하단 6dp 꼬리)
                        val userBubbleShape = RoundedCornerShape(
                            topStart = LiquidGlassTokens.USER_BUBBLE_RADIUS, topEnd = LiquidGlassTokens.USER_BUBBLE_RADIUS,
                            bottomStart = LiquidGlassTokens.USER_BUBBLE_RADIUS, bottomEnd = LiquidGlassTokens.USER_BUBBLE_TAIL,
                        )
                        Column(
                            // 1.0.103 — Apple Liquid Glass 필 버블: 둥근 모서리 + 한쪽만 살짝 각진 코너
                            // 1.0.116 — 단일 유리 함수 noxGlassSurface 로 통일, 중복 .border 제거 (림은 유리 함수가 그린다)
                            Modifier.widthIn(max = 540.dp)
                                .noxGlassSurface(userBubbleShape, cornerRadius = LiquidGlassTokens.USER_BUBBLE_RADIUS)
                                .background(NexusColors.UserBubble)
                                .background(brush = userBubbleGradientBrush())
                                .combinedClickable(
                                    interactionSource = noRipple, indication = null,
                                    onClick = { actionsExpanded = !actionsExpanded },
                                    onLongClick = { if (onReact != null) pickerOpen = !pickerOpen },
                                )
                                .padding(horizontal = 15.dp, vertical = 10.dp),
                        ) {
                            // 1.0.43 — 인용 답장 박스
                            if (item.replyToText.isNotBlank()) {
                                QuoteBox(item.replyToSender.ifBlank { "나" }, item.replyToText, modifier = Modifier.padding(bottom = 6.dp), tint = NexusColors.Dim)
                            }
                            // 1.0.35 — 사용자가 첨부한 사진을 말풍선에 바로 미리보기
                            val previewB64 = item.userImageB64
                            if (!previewB64.isNullOrBlank()) {
                                ImagePreviewB64(previewB64, Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)))
                                Spacer(Modifier.height(6.dp))
                            }
                            if (item.files.isNotEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 3.dp)) {
                                    GlyphIcon(Glyph.ATTACH, NexusColors.Dim, size = 11.dp)
                                    Spacer(Modifier.width(5.dp))
                                    Text(item.files.joinToString(", ").take(60), color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            SelectionContainer { Text(displaySource, color = NexusColors.UserBubbleText, fontSize = 14.sp, lineHeight = 21.sp, letterSpacing = (-0.15).sp) }
                            // 1.0.55 — 프롬프트 자동수정으로 다듬어진 프롬프트를 원문 아래 작은 캡션으로 보여 준다
                            if (item.refinedPrompt.isNotBlank()) {
                                Spacer(Modifier.height(5.dp))
                                Text(
                                    Prompt.refinedPromptCaption(item.refinedPrompt),
                                    color = NexusColors.Dim, fontSize = 11.sp, lineHeight = 15.sp,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    // 1.0.45 — 전송 실패 말풍선: 카톡처럼 빨간 ! 옆에 [↻ 재전송] · [삭제]
                    if (item.sendFailed) {
                        Row(
                            Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(ReadReceipts.FAILED_LABEL, color = NexusColors.Red, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
                            if (onResend != null) {
                                Row(
                                    Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                                        .bouncyClick { onResend() }.padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    GlyphIcon(Glyph.REFRESH, NexusColors.Mist, size = 11.dp)
                                    Spacer(Modifier.width(4.dp))
                                    Text(OfflineChatPolicy.RESEND_LABEL, color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            if (onDeleteFailed != null) {
                                Row(
                                    Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                                        .bouncyClick { onDeleteFailed() }.padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(OfflineChatPolicy.DELETE_LABEL, color = NexusColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                    // 1.0.43 — 이모지 리액션 칩 + 길게 눌러/반응 버튼으로 여는 선택 줄
                    ReactionChips(item.reactions, Modifier.padding(top = 4.dp))
                    // 1.0.46 — 답장·반응 버튼은 말풍선 아래 작은 줄로 분리 (읽음 `1` 은 말풍선 바닥 옆에 고정)
                    // 1.0.112 — 옛 메시지마다 상시 떠 있던 버튼 줄을 기본 숨김: 말풍선을 탭/길게 누르면 펼쳐진다
                    if (onReply != null || onReact != null) {
                        AnimatedVisibility(
                            visible = actionsExpanded || pickerOpen,
                            enter = fadeIn(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)) + expandVertically(NexusMotion.appleSpring()),
                            exit = fadeOut(tween(160, easing = NexusMotion.AppleEase)) + shrinkVertically(NexusMotion.appleSpring()),
                        ) {
                            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (onReply != null) MiniAction(Glyph.REPLY, "답장") { onReply() }
                                if (onReact != null) MiniAction(Glyph.REACTION, "반응") { pickerOpen = !pickerOpen }
                            }
                        }
                    }
                    if (pickerOpen && onReact != null) {
                        ReactionPickerRow(onPick = { e -> onReact(e); pickerOpen = false }, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
            Role.NEXUS -> {
                // 1.0.38 — 방금 생성된 최신 AI 응답에만 2000타/분(30ms 간격) 타자 모션을 적용한다.
                //          히스토리를 다시 열거나 오래된 메시지는 item.time 이 오래돼 즉시 전체가 보인다.
                // 1.0.48 — 음성 출력이 켜져 있으면 말하는 속도(배속 반영)에 맞춰 한 글자씩 타자하듯 나오고,
                //          스트리밍이 끝난 뒤에도 아직 말하는 중이면 지금 말하고 있는 위치([speaker.speechStartedAt])를
                //          그대로 이어받아 말하는 속도와 글자 나오는 속도가 똑같이 맞물린다.
                val freshReply = remember(item.time) { System.currentTimeMillis() - item.time < Greetings.FRESH_REPLY_WINDOW_MS }
                val bubbleApp = LocalContext.current.applicationContext as? com.nexus.agent.NexusApp
                val zeroVerFlow = remember { MutableStateFlow(0) }
                val bubbleVer by (bubbleApp?.settings?.version ?: zeroVerFlow).collectAsState()
                val voiceFeedbackOn = remember(bubbleVer) { bubbleApp?.settings?.voiceFeedback != "off" }
                val typingKey = remember(item.time, item.id) { "${item.id}_${item.time}" }
                // 1.0.53 — streamText 스트리밍으로 이미 화면에 나온 답변(item.streamed)은 말풍선 전환 시 0부터 다시 타이핑하지 않는다.
                //          음성이 켜져 있고 아직 읽는 중이면 지금 말한 위치(spokenChars)부터 자연스럽게 이어서 보여 준다.
                val bubbleSpeaker = bubbleApp?.speaker
                val speakingNow = (bubbleSpeaker?.speechStartedAt?.value ?: 0L) > 0L || (bubbleSpeaker?.spokenChars?.value ?: 0) > 0
                val speechEnded = (bubbleSpeaker?.speechEndedAt?.value ?: 0L) >= item.time
                val alreadyShown = ReplyTyping.instant(item.streamed, voiceFeedbackOn, speechEnded)
                // 1.0.80 — 이미 화면에 보인(스트리밍 완료·타이핑 완료) 답변은 다시 지우고 타자 치지 않는다
                val alreadyTyped = alreadyShown || typingKey in finishedTyping
                val plainTypingEligible = allowTyping && freshReply && item.text.isNotBlank() && !item.text.contains("```") &&
                    item.generatedFiles.isEmpty() && !RichBlockParser.hasRichContent(item.text) && !item.text.contains("[react:") &&
                    typingKey !in finishedTyping
                // 1.0.53 — 이미 스트리밍으로 보여 준 답변은 즉시 완성 상태 (finishedTyping 에 즉시 등록)
                val typingEligible = plainTypingEligible && !alreadyTyped
                // 1.0.80 — 재타이핑 방지: 아이템 고유 id 로 상태를 고정해 재구성·목록 갱신에도 0부터 다시 세지 않는다
                var typedChars by remember(item.id) {
                    mutableIntStateOf(
                        ReplyTyping.initialChars(
                            typingEligible = typingEligible,
                            length = displaySource.length,
                            alreadyStreamed = item.streamed,
                            voiceOn = voiceFeedbackOn,
                            speaking = speakingNow,
                            speechEnded = speechEnded,
                            spokenMapped = if (bubbleSpeaker != null) com.nexus.agent.voice.LiveSpeech.mapSpokenToDisplay(
                                displaySource, bubbleSpeaker.spokenChars.value, bubbleSpeaker.speechTotalChars.value,
                            ) else 0,
                        )
                    )
                }
                // 1.0.49 — LaunchedEffect 키를 item.time 하나로 고정해 상태 변화 때마다 typedChars 가 0 으로 되돌아가지 않게 한다.
                LaunchedEffect(item.time) {
                    if (!typingEligible) {
                        typedChars = monotonicTyped(typedChars, displaySource.length, displaySource.length)
                        // 1.0.53 — 스트리밍으로 이미 다 보여 준 답변은 다시 타이핑하지 않도록 완료로 등록
                        if (item.streamed || !freshReply) finishedTyping.add(typingKey)
                        return@LaunchedEffect
                    }
                    val spk = bubbleApp?.speaker
                    fun voiceStillOn(): Boolean = bubbleApp?.settings?.voiceFeedback != "off"
                    var synced = false
                    if (voiceFeedbackOn && spk != null) {
                        // 1.0.49 — 실제 소리가 시작될 때까지 최대 5초 기다린다 (그전에 글자가 먼저 도망가지 않게)
                        val deadline = System.currentTimeMillis() + VOICE_SYNC_WAIT_MS
                        while (voiceStillOn() && spk.speechStartedAt.value <= 0L && spk.spokenChars.value <= 0 && System.currentTimeMillis() < deadline) {
                            delay(33L)
                        }
                        val started = voiceStillOn() && (spk.speechStartedAt.value > 0L || spk.spokenChars.value > 0)
                        if (!started && voiceStillOn() && spk.speechEndedAt.value >= item.time) {
                            // 1.0.53 — 기다리는 사이 스피커가 이미 다 읽고 끝났으면 바로 전체를 보여 준다
                            typedChars = monotonicTyped(typedChars, displaySource.length, displaySource.length)
                            synced = true
                        } else if (started) {
                            // 1.0.49 — 실제 재생 위치(spokenChars)를 화면 본문에 비율 매핑해 한 글자씩 따라간다.
                            //          항상 단조 증가만 허용해 썼다 지워졌다 하는 현상을 없앤다.
                            while (true) {
                                if (!voiceStillOn() || spk.speechStartedAt.value <= 0L) {
                                    typedChars = monotonicTyped(typedChars, displaySource.length, displaySource.length)
                                    break
                                }
                                val target = com.nexus.agent.voice.LiveSpeech.mapSpokenToDisplay(
                                    displaySource, spk.spokenChars.value, spk.speechTotalChars.value,
                                )
                                typedChars = monotonicTyped(typedChars, target, displaySource.length)
                                if (typedChars >= displaySource.length) break
                                delay(33L)
                            }
                            synced = typedChars >= displaySource.length
                        }
                    }
                    if (!synced && typedChars < displaySource.length) {
                        if (!voiceStillOn()) {
                            // 1.0.53 — 음성 읽기가 꺼져 있으면 30ms/글자 느린 타자 대신 GPT급 초고속 타이핑(10ms · 청크)으로 쫙 완성
                            val chunk = ReplyTyping.fastChunk(displaySource.length)
                            while (typedChars < displaySource.length) {
                                delay(Greetings.REPLY_TYPING_FAST_INTERVAL_MS)
                                typedChars = monotonicTyped(typedChars, typedChars + chunk, displaySource.length)
                            }
                        } else {
                            // 음성은 켜져 있는데 5초 안에 소리가 시작되지 않으면(타임아웃) 기존 빠른 타자(30ms/글자)로 폴백
                            while (typedChars < displaySource.length) {
                                delay(Greetings.REPLY_TYPING_INTERVAL_MS)
                                // 1.0.52 — 소리가 5초보다 늦게 나오기 시작하면 그때부터라도 실제 재생 위치를 따라간다 (뒤로 가지는 않는다)
                                val talking = voiceStillOn() && spk != null && spk.speechStartedAt.value > 0L
                                val next = if (talking) com.nexus.agent.voice.LiveSpeech.mapSpokenToDisplay(
                                    displaySource, spk!!.spokenChars.value, spk.speechTotalChars.value,
                                ) else typedChars + 1
                                typedChars = monotonicTyped(typedChars, next, displaySource.length)
                            }
                        }
                    }
                    finishedTyping.add(typingKey)
                }
                val typingActive = typingEligible && typedChars < displaySource.length
                val shownText = if (typingActive) displaySource.take(typedChars) else displaySource
                // 1.0.42 — LazyColumn 모든 말풍선에 animateContentSize 를 걸면 스크롤·타자 프레임을 깎아먹어 제거
                Column(
                    Modifier.fillMaxWidth().combinedClickable(
                        interactionSource = noRipple, indication = null,
                        // 1.0.112 — 탭: 말하는 중이면 바로 끊고, 옛 메시지면 액션 줄을 펼친다
                        onClick = {
                            if (speakingNow) bubbleSpeaker?.stop()
                            actionsExpanded = !actionsExpanded
                        },
                        onLongClick = { if (onReact != null) pickerOpen = !pickerOpen; actionsExpanded = true },
                    )
                ) {
                    // 1.0.80 — 클로드식 '생각 과정' 카드: 완료 후에도 접힌 1줄로 남고 누르면 전체 사고 로그가 펼쳐진다
                    if (item.thinkingLog.isNotBlank()) {
                        ChatThinkingCard(item.thinkingLog, running = false, failed = item.thinkingFailed, modifier = Modifier.padding(bottom = 6.dp))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 1.0.104 — 작은 NOX 유리 뱃지(점) 위에 로고가 뜬다 — 답변 상단에 깔끔하게 붙는 유리 질감
                        Box(
                            Modifier.size(24.dp).noxGlassSurface(CircleShape, cornerRadius = 12.dp, surfaceAlpha = 0.9f),
                            contentAlignment = Alignment.Center,
                        ) {
                            // 타자 모션 동안 NOX 로고가 계속 굴러가고, 완료되면 부드럽게 제자리로 멈춘다
                            NoxTypingLogo(typing = typingActive, size = 13.dp)
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(agentName, color = NexusColors.Faint, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.05).sp, maxLines = 1)
                        if (item.model.isNotBlank()) {
                            Text("  ${item.model}", color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        }
                        Spacer(Modifier.width(6.dp))
                        // 1.0.43 — 전송 시각
                        Text(formatChatTime(item.time), color = NexusColors.Faint, fontSize = 10.5.sp, maxLines = 1)
                    }
                    // 1.0.43 — 인용 답장 박스
                    if (item.replyToText.isNotBlank()) {
                        Spacer(Modifier.height(5.dp))
                        QuoteBox(item.replyToSender.ifBlank { "답장" }, item.replyToText, tint = NexusColors.Mist)
                    }
                    Spacer(Modifier.height(5.dp))
                    if (item.writingBox && !typingActive) {
                        // 1.0.115 — 단일 글쓰기 박스(WRITING_BOX): 말풍선 여러 개로 쪼개지 않고 카드 하나 + 복사 버튼으로 깔끔하게 보여 준다
                        WritingBoxCard(item)
                    } else if (typingActive) {
                        // 타자 중에는 부분 마크다운이 깨지지 않게 일반 텍스트 + 커서로 바로 그린다
                        SelectionContainer {
                            Text(
                                shownText + "▍",
                                color = NexusColors.Text.copy(alpha = 0.95f),
                                fontSize = ChatTypography.BODY_SP.sp,
                                lineHeight = ChatTypography.LINE_HEIGHT_SP.sp,
                                letterSpacing = (-0.1).sp,
                            )
                        }
                    } else {
                        val parts = remember(item.text) { splitMessage(Prompt.stripMoodTags(item.text)) }
                        var codeNo = 0
                        parts.forEachIndexed { idx, part ->
                            when (part) {
                                is MessagePart.Text -> {
                                    val t = part.text.trim()
                                    if (t.isNotEmpty()) {
                                        if (idx > 0) Spacer(Modifier.height(8.dp))
                                        SelectionContainer {
                                            // 1.0.30 — 제목·구분선·인용 박스·표·목록·인라인 스타일을 마크다운으로 렌더링
                                            // 1.0.112 — 본문 가독성: 15.5sp · 줄간격 24.5sp (1.58×)
                                            MarkdownMessage(t, color = NexusColors.Text.copy(alpha = 0.95f), fontSize = ChatTypography.BODY_SP.sp, lineHeight = ChatTypography.LINE_HEIGHT_SP.sp)
                                        }
                                    }
                                }
                                is MessagePart.Code -> {
                                    if (part.block.code.isNotBlank()) {
                                        if (idx > 0) Spacer(Modifier.height(10.dp))
                                        // 1.0.47 — 클로드처럼 짧은 그래프·차트·SVG 코드 블록(≤120줄)은 아티팩트 카드 대신 말풍선 안에서 바로 렌더링
                                        if (InlineChartPolicy.isInlineChart(part.block.lang, part.block.code)) {
                                            InlineWidgetCard(title = InlineChartPolicy.titleFor(part.block.code), source = part.block.code, sessionId = sessionId)
                                        } else {
                                            ChatCodeCard(part.block, codeNo, go, sessionId)
                                        }
                                        codeNo++
                                    }
                                }
                            }
                        }
                    }
                    if (item.sources.isNotEmpty()) SourceCard(item.sources)
                    if (item.deepOpinions.isNotEmpty()) DeepOpinionCard(item.deepOpinions)
                    // 1.0.25 — 생성된 문서·이미지·파일은 보관함에 자동 저장하지 않고 채팅에 다운로드 카드로 띄운다
                    item.generatedFiles.forEach { att -> GeneratedFileCard(att) }
                    // 1.0.43 — 이모지 리액션 칩 + 선택 줄
                    ReactionChips(item.reactions, Modifier.padding(top = 6.dp))
                    if (pickerOpen && onReact != null) {
                        ReactionPickerRow(onPick = { e -> onReact(e); pickerOpen = false }, modifier = Modifier.padding(top = 4.dp))
                    }
                    // 1.0.112 — 말풍선 밑 버튼 대청소: 옛 메시지마다 상시 뜨던 액션 줄을 기본 숨긴다.
                    //   가장 최신 AI 답변에만 작고 정돈된 액션 줄을 기본으로 보여 주고, 이전 메시지는 탭/길게 누르면 펼쳐진다.
                    AnimatedVisibility(
                        visible = ChatTypography.actionsVisibleByDefault(isLatestAnswer) || actionsExpanded,
                        enter = fadeIn(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)) + expandVertically(NexusMotion.appleSpring()),
                        exit = fadeOut(tween(160, easing = NexusMotion.AppleEase)) + shrinkVertically(NexusMotion.appleSpring()),
                    ) {
                        Row(
                            Modifier.padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            MiniAction(Glyph.COPY, "복사") {
                                runCatching {
                                    val cm = context.getSystemService(ClipboardManager::class.java)
                                    cm?.setPrimaryClip(ClipData.newPlainText("NOX", item.text))
                                }
                            }
                            if (onReply != null) MiniAction(Glyph.REPLY, "답장") { onReply() }
                            if (onReact != null) MiniAction(Glyph.REACTION, "반응") { pickerOpen = !pickerOpen }
                            if (canRegenerate) MiniAction(Glyph.REFRESH, "다시 생성") { onRegenerate() }
                        }
                    }
                }
            }
            Role.SYSTEM -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    Prompt.stripMoodTags(item.text), color = NexusColors.Dim, fontSize = 12.5.sp, textAlign = TextAlign.Center,
                    lineHeight = 18.sp, modifier = Modifier.widthIn(max = 560.dp).padding(vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * 1.0.115 — 단일 글쓰기 박스(WRITING_BOX) 카드.
 * "1000자 아무 말" 같은 글쓰기 요청 결과를 말풍선 여러 개로 잘라 헤더를 반복하지 않고,
 * 하나의 유리 카드(헤더 1번 + 본문 + 복사 버튼)로 통째로 보여 준다.
 */
@Composable
private fun WritingBoxCard(item: ChatItem) {
    val context = LocalContext.current
    val body = remember(item.text) { Prompt.stripMoodTags(item.text) }
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier.fillMaxWidth().noxGlassSurface(shape).padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(NexusColors.Panel2),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(Glyph.PENCIL, NexusColors.Mist, size = 15.dp) }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text("글쓰기", color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.15).sp)
                Text("${body.trim().length}자 · 글쓰기 박스", color = NexusColors.Faint, fontSize = 10.5.sp)
            }
            Row(
                Modifier.noxGlassSurface(RoundedCornerShape(50), cornerRadius = 15.dp)
                    .bouncyClick {
                        runCatching {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText("NOX", body))
                            android.widget.Toast.makeText(context, "복사했어요", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.COPY, NexusColors.Mist, size = 12.dp)
                Spacer(Modifier.width(4.dp))
                Text("복사", color = NexusColors.Mist, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(0.5.dp).background(NexusColors.Hairline))
        SelectionContainer {
            MarkdownMessage(body, color = NexusColors.Text.copy(alpha = 0.95f), fontSize = ChatTypography.BODY_SP.sp, lineHeight = ChatTypography.LINE_HEIGHT_SP.sp)
        }
    }
}

/**
 * 1.0.25 — 채팅 파일 다운로드 첨부 카드.
 * [다운로드] → MediaStore.Downloads 의 Download/NOX/ 에 실제 저장 + 토스트,
 * [열기] → FileProvider 로 기본 뷰어에서 열기,
 * 1.0.96 — [공유] → VideoEditor.shareFile(FileProvider) 로 안드로이드 공유 시트를 바로 띄운다 (카톡·메일 등),
 * [보관함에 저장] → 사용자가 원할 때만 라이브러리 탭에 저장.
 */
@Composable
private fun GeneratedFileCard(att: GeneratedFileAttachment) {
    val context = LocalContext.current
    val app = context.applicationContext as? NexusApp
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // 1.0.81 — 파일 생성 시 Download/NOX 에 바로 저장되므로(savedToDownloads) 카드가 처음부터 "저장됨" 상태로 뜬다
    var savedToDownloads by remember(att.path) { mutableStateOf(att.savedToDownloads) }
    var savedToLibrary by remember(att.path) { mutableStateOf(false) }
    val glyph = when (att.kind) {
        "image" -> Glyph.PHOTO
        "video" -> Glyph.VIDEO
        "document" -> Glyph.DOC
        else -> Glyph.ATTACH
    }
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp)
            .noxGlassSurface(RoundedCornerShape(18.dp)).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(NexusColors.Panel2),
                contentAlignment = Alignment.Center,
            ) { GlyphIcon(glyph, NexusColors.Mist, size = 17.dp) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(att.name, color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(att.metaLine(), color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 1.dp))
                // 1.0.81 — 자동 저장된 공용 다운로드 경로 표시 (바로 열 수 있게)
                if (savedToDownloads) {
                    Text("저장 위치 · " + att.savedLocation(), color = NexusColors.Green, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
                }
            }
            if (savedToDownloads) Badge("저장됨", NexusColors.Green)
            else if (savedToLibrary) Badge("보관함 저장됨", NexusColors.Mist)
        }
        // 1.0.35 — 이미지 결과물은 카드 안에 실제 이미지 미리보기를 먼저 보여 준다
        if (att.kind == "image") {
            val imgFile = File(att.path)
            if (imgFile.isFile) {
                Spacer(Modifier.height(9.dp))
                androidx.compose.runtime.key(imgFile.absolutePath, imgFile.length(), imgFile.lastModified()) {
                    ImagePreview(imgFile, Modifier.fillMaxWidth().heightIn(max = 340.dp).clip(RoundedCornerShape(11.dp)))
                }
            }
        }
        // 1.0.36 — 동영상 결과물은 카드 안에서 바로 재생해 볼 수 있는 미리보기를 보여 준다
        if (att.kind == "video") {
            val vidFile = File(att.path)
            if (vidFile.isFile) {
                Spacer(Modifier.height(9.dp))
                VideoPlayer(vidFile, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(11.dp)).background(Color.Black))
            }
        }
        Spacer(Modifier.height(9.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            CardAction(if (savedToDownloads) "다시 다운로드" else "다운로드", glyph = Glyph.DOWNLOAD, primary = true) {
                scope.launch {
                    val msg = withContext(Dispatchers.IO) { DeviceTools.downloadOutbox(context, att) }
                    if (msg.startsWith("다운로드")) savedToDownloads = true
                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            CardAction("열기", glyph = Glyph.PLAY) {
                val (ok, msg) = DeviceTools.openOutbox(context, att)
                if (!ok) android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
            // 1.0.96 — [공유] 버튼: FileProvider 기반 안드로이드 공유 시트로 카톡·메일·외부 앱에 바로 보낸다
            CardAction("공유", glyph = Glyph.SHARE) {
                val shareFile = File(att.path)
                if (!shareFile.isFile) {
                    android.widget.Toast.makeText(context, "공유할 파일이 없어요", android.widget.Toast.LENGTH_SHORT).show()
                } else if (!VideoEditor.shareFile(context, shareFile, att.mime.ifBlank { "*/*" })) {
                    android.widget.Toast.makeText(context, "공유할 앱이 없어요", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            CardAction("보관함에 저장", glyph = Glyph.LIBRARY) {
                val lib = app?.library
                scope.launch {
                    // 1.0.25 — 파일 복사·색인은 IO 스레드에서 (버튼 클릭 렉 방지)
                    val item = withContext(Dispatchers.IO) { lib?.addFile(File(att.path), att.name, "채팅 결과물", mime = att.mime) }
                    if (item != null) {
                        savedToLibrary = true
                        android.widget.Toast.makeText(context, "보관함에 저장했어요", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        android.widget.Toast.makeText(context, "보관함에 저장하지 못했어요", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}

/** AI 답변 아래 작고 흐린 미니 액션 (복사 · 답장 · 반응 · 다시 생성) */
@Composable
fun MiniAction(glyph: Glyph, label: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(glyph, NexusColors.Faint, size = 12.dp)
        Spacer(Modifier.width(5.dp))
        Text(label, color = NexusColors.Faint, fontSize = 11.5.sp)
    }
}

/** 웹 검색 출처: 접히는 카드 (Perplexity식) */
@Composable
fun SourceCard(sources: List<WebSource>) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 10.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).bouncyClick { open = !open }.padding(vertical = 5.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.SEARCH, NexusColors.Dim, size = 13.dp)
            Spacer(Modifier.width(6.dp))
            Text("출처 ${sources.size}개", color = NexusColors.Dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(3.dp))
            GlyphIcon(Glyph.DOWN, NexusColors.Faint, size = 12.dp, modifier = Modifier.rotate(if (open) 180f else 0f))
        }
        AnimatedVisibility(visible = open, enter = fadeIn(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)) + expandVertically(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)), exit = fadeOut(tween(200, easing = NexusMotion.AppleEase)) + shrinkVertically(tween(280, easing = NexusMotion.AppleEase))) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                sources.forEach { s ->
                    Row(
                        Modifier.fillMaxWidth().noxGlassSurface(RoundedCornerShape(14.dp))
                            .clickable { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.url))) } }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text("${s.n}", color = NexusColors.Mist, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(20.dp).padding(top = 1.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                s.title.ifBlank { s.url }, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 13.sp,
                                fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            if (s.url.isNotBlank()) {
                                Text(WebAnswer.domainOf(s.url), color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 1.0.24 — 깊게 생각하기: 답변 하단에 접히는 '참여 AI 분석 N건' 카드 (모델명·핵심 요약 → 펼치면 전체 의견) */
@Composable
private fun DeepOpinionCard(opinions: List<DeepOpinion>) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(top = 10.dp)) {
        Row(
            Modifier.clip(RoundedCornerShape(50)).bouncyClick { open = !open }.padding(vertical = 5.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.DEEP, NexusColors.Dim, size = 13.dp)
            Spacer(Modifier.width(6.dp))
            Text(DeepThink.participantsTitle(opinions.size), color = NexusColors.Dim, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.width(3.dp))
            GlyphIcon(Glyph.DOWN, NexusColors.Faint, size = 12.dp, modifier = Modifier.rotate(if (open) 180f else 0f))
        }
        AnimatedVisibility(visible = open, enter = fadeIn(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)) + expandVertically(tween(NexusMotion.SHEET_DURATION_MS, easing = NexusMotion.AppleEase)), exit = fadeOut(tween(200, easing = NexusMotion.AppleEase)) + shrinkVertically(tween(280, easing = NexusMotion.AppleEase))) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                opinions.forEach { o ->
                    var full by remember(o) { mutableStateOf(false) }
                    Column(
                        Modifier.fillMaxWidth().noxGlassSurface(RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(o.perspective, color = NexusColors.Mist, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(
                                "  ·  ${o.model}", color = NexusColors.Faint, fontSize = 11.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            o.summary.ifBlank { o.text.replace('\n', ' ').take(140) },
                            color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 12.5.sp, lineHeight = 18.sp,
                        )
                        if (o.text.length > o.summary.length + 20) {
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (full) "접기" else "전체 의견 보기", color = NexusColors.Dim, fontSize = 11.5.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.clip(RoundedCornerShape(50)).bouncyClick { full = !full }.padding(vertical = 3.dp),
                            )
                            if (full) {
                                Spacer(Modifier.height(4.dp))
                                SelectionContainer {
                                    Text(o.text, color = NexusColors.Text.copy(alpha = 0.82f), fontSize = 12.sp, lineHeight = 17.5.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Spinner(color: Color, size: Dp) {
    val inf = rememberInfiniteTransition(label = "spin")
    val phase by inf.animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "phase")
    Canvas(Modifier.size(size)) { drawSpinner(color, phase, 2.dp.toPx()) }
}

/**
 * 1.0.80 — 클로드식 '생각 과정' 카드 (완료된 말풍선 위).
 *  - 기본은 1줄 요약(마지막 사고 한 줄) + 회전 인디케이터, 탭하면 전체 사고·판단·도구 실행 로그가 펼쳐진다.
 */
@Composable
private fun ChatThinkingCard(log: String, running: Boolean, failed: Boolean = false, modifier: Modifier = Modifier) {
    var expanded by remember(log.hashCode()) { mutableStateOf(false) }
    val lines = remember(log) { log.lines().map { it.trim() }.filter { it.isNotEmpty() } }
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier.fillMaxWidth().noxGlassSurface(shape).clickable { expanded = !expanded }
            .animateContentSize(NexusMotion.springBouncy())
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (running) Spinner(NexusColors.Mist, 13.dp) else GlyphIcon(Glyph.SPARKLE, NexusColors.Mist, size = 13.dp)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                if (running) {
                    ThinkingShimmerText(
                        "생각 과정" + when { running -> " · 사고 중"; failed -> " · 실패"; else -> " · 완료" },
                        style = TextStyle(color = NexusColors.Dim, fontSize = 10.5.sp, lineHeight = 14.sp, fontWeight = FontWeight.Normal),
                    )
                } else {
                    Text(
                        "생각 과정" + when { running -> " · 사고 중"; failed -> " · 실패"; else -> " · 완료" },
                        color = NexusColors.Dim, fontSize = 10.5.sp, maxLines = 1,
                    )
                }
                Text(
                    lines.lastOrNull().orEmpty().take(80), color = NexusColors.Text.copy(alpha = 0.86f),
                    fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 14.dp, modifier = Modifier.rotate(if (expanded) 180f else 0f))
        }
        if (expanded) {
            // 1.0.116 — 생각 과정 본문이 길어도 화면을 통째로 잡아먹지 않게 260dp 안에서 부드럽게 스크롤한다
            val logScroll = rememberScrollState()
            LaunchedEffect(lines.size) {
                // 실시간 사고 로그가 추가되면 항상 끝까지 따라간다
                runCatching { logScroll.animateScrollTo(logScroll.maxValue) }
            }
            Column(
                Modifier.fillMaxWidth().heightIn(max = 260.dp)
                    .verticalScroll(logScroll)
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            ) {
                lines.forEach { line ->
                    Text(
                        "· $line", color = NexusColors.Text.copy(alpha = 0.78f), fontSize = 12.sp, lineHeight = 18.sp,
                        modifier = Modifier.padding(vertical = 1.5.dp),
                    )
                }
            }
        }
    }
}

/** 요청 정리 · 추론 · 단계별 실행 / 코딩 4단계 진행 카드 (테두리 없는 단일 패널) */
@Composable
private fun TaskProgressCard(
    state: AgentState,
    activeModel: String,
    expanded: Boolean = true,
    onExpandedChange: (Boolean) -> Unit = {},
    onStop: () -> Unit,
) {
    val deep = state.deepThink && state.deepSteps.isNotEmpty()
    val coding = state.coding && state.codingSteps.isNotEmpty()
    val shape = RoundedCornerShape(22.dp)
    val summary = state.requestSummary.ifBlank { state.goal }.trim()
    val model = activeModel.ifBlank { state.activeModel }
    val ok = state.lastStatus == "done"
    // 1.0.96 — 피클 스타일 실시간 경과 시간 타이머 (startedAt 기준 · 작업 중 1초마다 LaunchedEffect 로 갱신)
    var elapsedNow by remember(state.startedAt) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.running, state.startedAt) {
        if (state.running && state.startedAt > 0L) {
            while (true) {
                elapsedNow = System.currentTimeMillis()
                delay(1000L)
            }
        }
    }
    val elapsedText = if (state.running) TaskProgressUi.elapsedLabel(state.startedAt, elapsedNow) else ""
    // 1.0.96 — 작업 제목: 내부 설계 장문 대신 깔끔한 사용자 친화 작업명 ("GitHub 최신 APK 확인" · "화면 조작" 등)
    val titleText = state.taskTitle.ifBlank { TaskProgressUi.taskTitle(state.goal, state.requestSummary) }
    Column(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth()
            .noxGlassSurface(shape, cornerRadius = 22.dp)
            .clickable { onExpandedChange(!expanded) }
            .animateContentSize(NexusMotion.springBouncy())
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = if (expanded) 4.dp else 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (state.running) Spinner(NexusColors.Mist, 16.dp)
            else GlyphIcon(if (ok) Glyph.CHECK else Glyph.CLOSE, if (ok) NexusColors.Green else NexusColors.Red, size = 15.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        when {
                            deep -> if (state.running) DeepThink.progressTitle(state.deepSteps.size, true)
                            else if (state.lastStatus == "done") DeepThink.progressTitle(state.deepSteps.size, false, state.deepSteps.count { it.state == CodingStageState.DONE })
                            else "깊게 생각하기 · " + if (state.lastStatus == "stopped") "중지됨" else "실패"
                            coding -> if (state.running) "코딩 작업 · 진행 중" else "코딩 작업 · " + when (state.lastStatus) {
                                "done" -> "완료 (${state.codingSteps.size}단계)"
                                "stopped" -> "중지됨"
                                else -> "실패"
                            }
                            // 1.0.80 — 클로드식 사고 과정: "요청 정리 · 완료 (0단계)" 같은 형식 표기 대신 실제 판단을 보여 준다
                            state.running -> "생각 과정 · 사고 중"
                            else -> "생각 과정 · " + when (state.lastStatus) {
                                "done" -> "완료"
                                "stopped" -> "중지됨"
                                else -> "실패"
                            }
                        },
                        color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1, modifier = Modifier.weight(1f, fill = false),
                    )
                    // 1.0.96 — 피클 스타일 실시간 경과 시간 (0:12 지남 · 10:01 지남)
                    if (elapsedText.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Text(elapsedText, color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
                // 1.0.96 — 작업 제목은 내부 설계 장문("상태는 Terrain(heightmap)…") 대신 깔끔한 사용자 친화 작업명
                Text(
                    (if (state.running) titleText else summary).ifBlank { "요청을 살피는 중" },
                    color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, lineHeight = 20.sp,
                )
            }
            if (state.running) {
                Spacer(Modifier.width(8.dp))
                CircleButton(Glyph.STOP, onStop, size = 34.dp, bg = NexusColors.Panel3, fg = NexusColors.Text, iconSize = 15.dp)
            }
            Spacer(Modifier.width(6.dp))
            GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 15.dp, modifier = Modifier.rotate(if (expanded) 180f else 0f))
        }
        if (expanded) {
            // 1.0.116 — 펼진 생각 과정·실행 로그가 길어도 화면을 전부 잡아먹지 않게 260dp 안에서 부드럽게 스크롤한다
            val logScroll = rememberScrollState()
            val logSize = state.thinkingLog.length + state.steps.size * 31 + state.deepSteps.size * 17 + state.codingSteps.size * 19
            LaunchedEffect(logSize) {
                // 실시간으로 새 사고·실행 로그가 붙으면 끝까지 따라간다
                if (state.running) runCatching { logScroll.animateScrollTo(logScroll.maxValue) }
            }
            Column(
                Modifier.fillMaxWidth().heightIn(max = 260.dp)
                    .verticalScroll(logScroll)
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
            ) {
                // 1.0.117 — 4층 뇌 구조: 체크리스트 진행률(완료/전체)과 작업 메모 개수를 펼침 영역 상단에 보여 준다
                if (state.checklist.isNotEmpty()) {
                    ChecklistProgressBlock(state.checklist, state.notesCount)
                    Spacer(Modifier.height(6.dp))
                }
                if (deep) {
                    state.deepSteps.forEach { ds -> DeepStepRow(ds) }
                    if (state.running) {
                        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ThinkingShimmerText(
                                TaskProgressUi.currentAction(state.status, true),
                                style = TextStyle(color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal),
                            )
                        }
                    } else if (model.isNotBlank()) {
                        Text(model, color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
                    }
                } else if (coding) {
                    state.codingSteps.forEach { cs -> CodingStepRow(cs) }
                    // 1.0.96 — 지금 실행 중인 구체적 행동 한 줄 ("아키텍처 설계 중…" · "코드 작성 중…" · "'편집' 클릭 중…")
                    if (state.running) {
                        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ThinkingShimmerText(
                                TaskProgressUi.currentAction(state.status, true),
                                style = TextStyle(color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal),
                            )
                        }
                    } else if (model.isNotBlank()) {
                        Text(model, color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
                    }
                } else {
                    val lastStepThought = state.steps.lastOrNull()?.thought.orEmpty().trim()
                    val liveThought = state.thought.trim()
                    // 1.0.80 — 클로드식 전체 사고 과정 로그 (라우터 판단 → 도구/원격/검색/코딩 실행까지 실제 기록)
                    if (state.thinkingLog.isNotBlank()) {
                        Text("생각 과정", color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp))
                        state.thinkingLog.lines().filter { it.isNotBlank() }.forEach { line ->
                            Text(
                                "· $line", color = NexusColors.Text.copy(alpha = 0.82f), fontSize = 12.5.sp, lineHeight = 18.sp,
                                modifier = Modifier.padding(vertical = 1.5.dp),
                            )
                        }
                    } else if (liveThought.isNotBlank() && (state.running || liveThought != lastStepThought)) {
                        Row(
                            Modifier.padding(top = 6.dp, bottom = 2.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Text("추론", color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 2.dp, end = 8.dp))
                            Text(liveThought, color = NexusColors.Text.copy(alpha = 0.86f), fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
                        }
                    }
                    if (state.progress.isNotBlank()) {
                        Text("진행 · ${state.progress}", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    if (state.steps.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        state.steps.forEach { s -> StepLine(s) }
                    }
                    if (state.running) {
                        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            ThinkingShimmerText(
                                TaskProgressUi.currentAction(state.status, state.running),
                                style = TextStyle(color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal),
                            )
                        }
                    } else if (model.isNotBlank()) {
                        Text(model, color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * 1.0.120 — 상단 얇은 한 줄 진행 배너: `[단계 N/M] 제목 · 메모 K건`
 *  - TaskProgressCard 가 접혀 있어도 지금 몇 단계인지 한눈에 보이고, 탭하면 상세 카드를 펼친다.
 *  - 단일 유리 코드 noxGlassSurface 유지 · 이모티콘 0개 · 접근성 testTag(nox_task_banner)
 */
@Composable
private fun ProgressBanner(text: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp)
            .noxGlassSurface(shape, cornerRadius = 50.dp)
            .testTag("nox_task_banner")
            .semantics { contentDescription = "작업 진행 배너 · $text" }
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(Glyph.LIST, NexusColors.Mist, size = 12.dp)
        Spacer(Modifier.width(7.dp))
        Text(
            text, color = NexusColors.Text, fontSize = 12.sp, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(6.dp))
        GlyphIcon(Glyph.CHEVRON, NexusColors.Dim, size = 12.dp)
    }
}

@Composable
private fun ChecklistProgressBlock(steps: List<PlanStep>, notesCount: Int) {
    val done = steps.count { it.status == StepStatus.DONE }
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "체크리스트 $done/${steps.size}",
            color = NexusColors.Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text("메모 ${notesCount}건", color = NexusColors.Dim, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
    steps.forEach { step ->
        val active = step.status == StepStatus.ACTIVE
        val line = buildString {
            append(step.status.marker).append(' ').append(step.id).append("단계. ").append(step.title)
            if (active && step.doneWhen.isNotBlank()) append(" · ").append(step.doneWhen)
        }
        Text(
            line,
            color = when (step.status) {
                StepStatus.ACTIVE -> NexusColors.Text
                StepStatus.DONE -> NexusColors.Dim
                else -> NexusColors.Faint
            },
            fontSize = 12.sp, lineHeight = 17.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 1.5.dp),
        )
    }
}

@Composable
private fun DeepStepRow(step: DeepStep) {
    Row(Modifier.padding(vertical = 5.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 2.dp).size(16.dp), contentAlignment = Alignment.Center) {
            when (step.state) {
                CodingStageState.RUNNING -> Spinner(NexusColors.Mist, 14.dp)
                CodingStageState.DONE -> GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 14.dp)
                CodingStageState.FAILED -> GlyphIcon(Glyph.CLOSE, NexusColors.Red, size = 14.dp)
                CodingStageState.PENDING -> Box(Modifier.size(5.dp).clip(CircleShape).background(NexusColors.Faint))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${step.perspective} · ${step.model}",
                color = if (step.state == CodingStageState.PENDING) NexusColors.Faint else NexusColors.Text,
                fontSize = 13.sp,
                fontWeight = if (step.state == CodingStageState.RUNNING) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (step.note.isNotBlank()) {
                Text(
                    step.note, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 18.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun CodingStepRow(step: CodingStep) {
    Row(Modifier.padding(vertical = 5.dp).fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 2.dp).size(16.dp), contentAlignment = Alignment.Center) {
            when (step.state) {
                CodingStageState.RUNNING -> Spinner(NexusColors.Mist, 14.dp)
                CodingStageState.DONE -> GlyphIcon(Glyph.CHECK, NexusColors.Mist, size = 14.dp)
                CodingStageState.FAILED -> GlyphIcon(Glyph.CLOSE, NexusColors.Red, size = 14.dp)
                CodingStageState.PENDING -> Box(Modifier.size(5.dp).clip(CircleShape).background(NexusColors.Faint))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${step.n}. ${step.title}",
                color = if (step.state == CodingStageState.PENDING) NexusColors.Faint else NexusColors.Text,
                fontSize = 13.sp,
                fontWeight = if (step.state == CodingStageState.RUNNING) FontWeight.SemiBold else FontWeight.Medium,
            )
            if (step.thought.isNotBlank()) {
                Text(
                    step.thought, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 2.dp),
                )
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

/** 1.0.110 — 맑은 유리 위에서도 또렷이 읽히는 입력창 플레이스홀더 색 (다크 alpha 0.68 · 라이트 #111114 alpha 0.62) */
private fun inputBarPlaceholderColor(): Color =
    NexusColors.Text.copy(alpha = if (NexusColors.isDark) LiquidGlassTokens.PLACEHOLDER_ALPHA_DARK else LiquidGlassTokens.PLACEHOLDER_ALPHA_LIGHT)

/** 1.0.110 — 유리 위 보조 아이콘(＋ ·) 대비 상향 */
private fun inputBarGlyphColor(): Color =
    if (NexusColors.isDark) NexusColors.Text.copy(alpha = LiquidGlassTokens.GLASS_ICON_ALPHA_DARK) else NexusColors.Text

/**
 * 바닥 고정 단일 캡슐 입력창 (1.0.112 — ChatGPT · Claude · Gemini 식 초단순 컴포저)
 *  - 왼쪽: `+` 버튼 하나 (첨부 · 카메라 · 말 다듬기 · 음성 읽기 · 능력 토글 · 예약은 `+` 메뉴로 수납)
 *  - 가운데: 자동 높이 증가 멀티라인 입력 필드 ("말 걸기")
 *  - 오른쪽: 주 액션 버튼 1개 — 비었을 땐 통화(마이크), 글 입력 시 전송, 응답 생성 중엔 정지
 */
@Composable
fun InputBar(
    input: String,
    onInput: (String) -> Unit,
    placeholder: String,
    running: Boolean,
    allowSendWhileRunning: Boolean = false,
    listening: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onStopListening: () -> Unit,
    onCall: () -> Unit,
    onTools: () -> Unit,
    showCallButton: Boolean = true,
    /** 1.0.104 — 배경 소스 상태 — 주어지면 유리 컴포저 뒤에 스크롤 메시지가 실제로 블러되어 비친다 */
    backdrop: BackdropBlurState? = null,
    /** 1.0.106 — 스크롤 속도 상태 (하위 호환 인자 · 버튼은 1.0.110 부터 제자리 고정) */
    scroll: ScrollVelocityState? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val borderAlpha by animateFloatAsState(if (focused) 0.30f else 0.0f, NexusMotion.easeOut(260), label = "border")
    // 1.0.85 — 채팅 입력창을 떠나면(화면 전환 등) 타이핑 일시정지를 해제한다 (끝난 뒤 3초 뒤 자동 복구)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { com.nexus.agent.voice.AlwaysOnVoiceService.setChatTypingPaused(false) }
    }
    // 1.0.103 — Apple Liquid Glass 풀 필 컴포저(28dp) + 작업 중 360° 회전 빔 + 전송↔중지 모핑
    // 1.0.106 — 무거운 하단 바 없이 화면 아래에 가볍게 맺혀 떠 있는 길쭉한 투명 물방울 캡슐 하나
    val shape = RoundedCornerShape(28.dp)
    // 1.0.116 — 컴포저도 다른 모든 박스와 똑같이 단일 유리 함수 noxGlassSurface 하나만 호출한다
    //   (터치 물결 리플 → 실시간 백드롭 블러 + AGSL 굴절(cornerRadius 28dp) → FLOATING 유리·스크림·림)
    // 1.0.110 — 스크롤해도 입력창이 움직이거나 줄지 않는다 (스크롤 반응 패럴랙스·축소 제거)
    val gloss = 1f
    // 1.0.112 — 주 액션 버튼 1개: 비어 있으면 통화/음성, 글 입력 시 전송, 응답 생성 중엔 정지
    val actionGlyph = when {
        running && allowSendWhileRunning && input.isNotBlank() -> Glyph.SEND
        running -> Glyph.STOP
        input.isNotBlank() -> Glyph.SEND
        listening -> Glyph.STOP
        showCallButton -> Glyph.PHONE
        else -> Glyph.SEND
    }
    val actionIsStop = actionGlyph == Glyph.STOP
    val actionBg by animateColorAsState(
        targetValue = when {
            actionIsStop -> LiquidGlassTokens.ROSE
            input.isNotBlank() || showCallButton || running -> NexusColors.Mist
            else -> NexusColors.Panel2
        },
        animationSpec = tween(320, easing = NexusMotion.EaseOut), label = "composerActionBg",
    )
    val actionFg by animateColorAsState(
        targetValue = when {
            actionIsStop -> Color.White
            input.isNotBlank() || showCallButton || running -> NexusColors.OnMist
            else -> NexusColors.Faint
        },
        animationSpec = tween(320, easing = NexusMotion.EaseOut), label = "composerActionFg",
    )
    Row(
        // 1.0.120 — 하단 여백을 12dp 로 정돈해 멀티라인 입력창이 여러 줄로 늘어나도 아래 칩·내비게이션 바와 겹치지 않게 한다
        Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 12.dp).fillMaxWidth().heightIn(min = 52.dp)
            // 1.0.38 — 입력창 높이 변화(여러 줄)도 탄성 스프링으로 부드럽게 늘어난다
            .animateContentSize(NexusMotion.springBouncy())
            // 1.0.104 — 실제 백드롭 블러 레이어를 먼저 깔고 → Liquid Glass 필(초투명 틴트) → 2.2dp 화이트-실버 빔
            // 1.0.105 — 터치 물결 리플 + AGSL 액체 굴절(API 33+) 연결
            // 1.0.116 — 켜팅바 파이프라인을 그대로 담은 단일 유리 함수로 통일 (다른 모든 박스도 이 함수를 쓴다)
            .noxGlassSurface(
                shape = shape,
                cornerRadius = 28.dp,
                tint = if (focused) NexusColors.Mist.copy(alpha = borderAlpha * 0.35f) else Color.Transparent,
                borderAlpha = gloss,
                backdropOverride = backdrop,
            )
            .composerBeam(active = running, shape = shape, strokeWidth = 2.2.dp)
            .testTag("nox_input_bar")
            .semantics { contentDescription = "메시지 입력창 영역" }
            .padding(start = 5.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 왼쪽 — `+` 버튼 하나 (부가 옵션 전부 이 메뉴로 수납)
        CircleButton(Glyph.PLUS, onTools, size = 34.dp, bg = Color.Transparent, fg = inputBarGlyphColor(), iconSize = 18.dp, contentDescription = "첨부·도구 열기", testTag = "nox_btn_tools")
        BasicTextField(
            value = input,
            // 1.0.29 — 엔터 두 번(끝이 \n\n / \r\n\r\n)이면 즉시 전송. 내용 없는 엔터 두 번은 공백만 정리.
            // 1.0.85 — 타자 칠 때마다 상시 마이크 감시를 잠시 멈춘다 (타자 소리·주변 소음으로 마이크를 켜지 않게)
            onValueChange = { next ->
                com.nexus.agent.voice.AlwaysOnVoiceService.setChatTypingPaused(true)
                when {
                    ComposerHelper.shouldSendOnDoubleEnter(input, next) -> {
                        onInput(ComposerHelper.stripTrailingNewlines(next))
                        onSend()
                    }
                    ComposerHelper.isBlankDoubleEnter(input, next) -> onInput(ComposerHelper.stripTrailingNewlines(next))
                    else -> onInput(next)
                }
            },
            // 1.0.120 — maxLines = 5 를 넘는 멀티라인 입력은 BasicTextField 내부 스크롤로 매끄럽게 이어지고,
            //           높이 상한(heightIn max)을 두어 입력창이 화면을 잡아먹지 않게 한다
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp).heightIn(max = 132.dp)
                .testTag("nox_input_message")
                .semantics { contentDescription = "메시지 입력" }
                .onFocusChanged {
                // 1.0.85 — 입력창에 포커스가 있는 동안(키보드 올라옴)도 상시 마이크를 잠시 멈춘다
                val nowFocused = it.isFocused
                if (nowFocused != focused) {
                    focused = nowFocused
                    com.nexus.agent.voice.AlwaysOnVoiceService.setChatTypingPaused(nowFocused)
                }
            },
            textStyle = TextStyle(color = NexusColors.Text, fontSize = 15.sp, lineHeight = 22.sp, letterSpacing = (-0.15).sp),
            cursorBrush = SolidColor(NexusColors.Mist),
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            decorationBox = { inner ->
                Box {
                    if (input.isEmpty()) Text(placeholder, color = inputBarPlaceholderColor(), fontSize = 15.sp, letterSpacing = (-0.15).sp, maxLines = 1)
                    inner()
                }
            },
        )
        Spacer(Modifier.width(2.dp))
        // 상황별 단일 주 버튼: 대화형 응답 중 추가 전송 허용 · 생성 중 중지 · 글자 있음 전송 · 비어 있음 음성 통화
        // 1.0.103 — 전송(Apple Blue) ↔ 중지(Soft Rose) 색·아이콘을 AnimatedContent 로 부드럽게 모핑
        AnimatedContent(
            targetState = actionGlyph,
            transitionSpec = {
                (fadeIn(tween(180, easing = NexusMotion.EaseOut)) + scaleIn(tween(180, easing = NexusMotion.EaseOut), initialScale = 0.86f)) togetherWith
                    (fadeOut(tween(120, easing = NexusMotion.EaseOut)) + scaleOut(tween(120, easing = NexusMotion.EaseOut), targetScale = 0.86f))
            },
            label = "composerActionMorph",
        ) { g ->
            when (g) {
                Glyph.STOP -> if (running && !(allowSendWhileRunning && input.isNotBlank())) {
                    CircleButton(Glyph.STOP, onStop, size = 34.dp, bg = actionBg, fg = actionFg, iconSize = 13.dp, contentDescription = "응답 정지", testTag = "nox_btn_stop")
                } else {
                    CircleButton(Glyph.STOP, onStopListening, size = 34.dp, bg = actionBg, fg = actionFg, iconSize = 13.dp, contentDescription = "음성 인식 정지", testTag = "nox_btn_stop_listening")
                }
                Glyph.PHONE -> CircleButton(Glyph.PHONE, onCall, size = 34.dp, bg = actionBg, fg = actionFg, iconSize = 15.dp, contentDescription = "음성 통화 시작", testTag = "nox_btn_call")
                else -> CircleButton(Glyph.SEND, onSend, size = 34.dp, bg = actionBg, fg = actionFg, iconSize = 16.dp, contentDescription = "메시지 보내기", testTag = "nox_btn_send")
            }
        }
    }
}

/**
 * 1.0.34 — 클로드(Claude) 스타일 아티팩트 카드.
 * 카드 본체나 `열기`를 누르면 **화면 이동 없이** 채팅 위를 덮는 전체화면 아티팩트 뷰어([ArtifactSheet])가 바로 열린다.
 * `편집`은 기존 코드 편집기(Screen.CODE)로 이어진다.
 */
@Composable
fun ChatCodeCard(block: CodeBlock, index: Int, go: (Screen) -> Unit, sessionId: Long? = null) {
    val context = LocalContext.current
    val ext = remember(block) { codeExtension(block.lang, block.code) }
    val artifact = remember(ext) { isPreviewableExt(ext) }
    val name = remember(block, index) { artifactFileName(block, index) }
    val lines = remember(block.code) { block.code.count { it == '\n' } + 1 }
    val snippet = remember(block.code) { block.code.lineSequence().take(3).joinToString("\n").take(180) }
    val shape = RoundedCornerShape(18.dp)
    fun save() {
        // 1.0.23 — 코딩 결과물은 아티팩트 보관함으로, 문서 같은 비코딩 결과물은 라이브러리로
        saveArtifactAuto(context, name, block.code)
    }
    fun openViewer() {
        // 1.0.97 — 이 카드가 그려진 대화방(홈이면 현재 방, 자동화면 팀 방 id)을 그대로 뷰어에 넘긴다
        val app = context.applicationContext as? com.nexus.agent.NexusApp
        val sid = sessionId ?: if (com.nexus.agent.NexusApp.activeScreenName == "AUTOMATION") {
            app?.team?.state?.value?.session?.chatId?.takeIf { it > 0L } ?: 0L
        } else app?.agent?.activeSessionId?.value
        ArtifactSheet.open(name, block.code, if (artifact) ViewerTab.PREVIEW else ViewerTab.CODE, sid)
    }
    Column(
        Modifier.fillMaxWidth()
            .noxGlassSurface(shape)
    ) {
        // 카드 본체 — 누르면 전체화면 아티팩트 뷰어
        Column(Modifier.fillMaxWidth().bouncyClick { openViewer() }) {
            Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 11.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).clip(RoundedCornerShape(10.dp))
                        .background(if (artifact) NexusColors.Cyan.copy(alpha = 0.14f) else NexusColors.Panel2),
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(if (artifact) Glyph.ARTIFACT else Glyph.CODE, if (artifact) NexusColors.Cyan else NexusColors.Mist, size = 17.dp) }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        name, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.15).sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Row(Modifier.padding(top = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Badge(artifactKind(block.lang, block.code), if (artifact) NexusColors.Cyan else NexusColors.Mist)
                        Text("${if (artifact) "아티팩트" else "코드"} · ${lines}줄", color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1)
                    }
                }
                GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 14.dp)
            }
            if (snippet.isNotBlank()) {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(10.dp))
                        .background(NexusColors.Panel2).padding(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Text(
                        snippet, color = NexusColors.Dim, fontSize = 11.sp, lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }
        }
        Box(Modifier.fillMaxWidth().height(0.5.dp).background(NexusColors.Line.copy(alpha = 0.7f)))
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
                Spacer(Modifier.width(6.dp))
                CardAction("열기", glyph = Glyph.SPARKLE, primary = true) { openViewer() }
            } else {
                CardAction("편집기에서 열기", glyph = Glyph.CODE) {
                    save()
                    StudioHandoff.put(StudioDraft(name, block.code, preview = false))
                    go(Screen.CODE)
                }
                Spacer(Modifier.width(6.dp))
                CardAction("열기", glyph = Glyph.ARTIFACT, primary = true) { openViewer() }
            }
        }
    }
}

@Composable
private fun CardAction(text: String, glyph: Glyph? = null, primary: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Row(
        Modifier
            .glow(NexusColors.Mist, radius = 10.dp, corner = 24.dp, alpha = if (primary) 0.22f else 0f)
            .clip(shape).background(if (primary) NexusColors.Mist else Color.Transparent)
            .bouncyClick(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) {
            GlyphIcon(glyph, if (primary) NexusColors.OnMist else NexusColors.Dim, size = 13.dp)
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = if (primary) NexusColors.OnMist else NexusColors.Text.copy(alpha = 0.88f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** 1.0.36 — 피클식 친구 채팅: AI가 응답을 생성하는 동안 점 3개가 통통 튀는 '입력 중…' 말풍선 */
@Composable
fun TypingIndicatorBubble() { TypingIndicatorBubble(label = "") }

/** 1.0.103 — 자동화 단톡방용: '입력 중…' 옆에 현재 말하는 중인 AI 역할명·상태를 한 줄로 보여 준다
 *  (3개 점 바운스 대쳴 ThinkingShimmerText + Liquid Glass 필) */
@Composable
fun TypingIndicatorBubble(label: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(22.dp).noxGlassSurface(CircleShape, cornerRadius = 11.dp),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.SPARKLE, NexusColors.Mist, size = 12.dp) }
        Row(
            Modifier.noxGlassSurface(RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ThinkingShimmerText("입력 중…", style = TextStyle(color = NexusColors.Dim, fontSize = 12.5.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium))
        }
        if (label.isNotBlank()) {
            Text(
                "· ${label}", color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

/**
 * 1.0.36 — 첨부 파일 칩 목록 (일반 채팅 · 이미지 · 동영상 화면 공통).
 * 오른쪽(CLOSE) 버튼을 누르면 [onRemove] 로 즉시 첨부 목록에서 제거된다.
 */
@Composable
fun AttachmentChipRow(attachments: List<ChatAttachment>, onRemove: (ChatAttachment) -> Unit, modifier: Modifier = Modifier) {
    if (attachments.isEmpty()) return
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        attachments.forEach { a ->
            val isVideo = a.mime.startsWith("video/") || a.name.lowercase().let { it.endsWith(".mp4") || it.endsWith(".mov") || it.endsWith(".webm") || it.endsWith(".mkv") }
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                    .padding(start = 12.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(
                    if (a.imageJpegB64 != null) Glyph.CAMERA else if (isVideo) Glyph.VIDEO else Glyph.ATTACH,
                    NexusColors.Dim, size = 13.dp,
                )
                Spacer(Modifier.width(6.dp))
                val chipLabel = a.name.take(24) + when {
                    a.imageJpegB64 != null -> " · 사진"
                    isVideo -> " · 동영상"
                    !a.text.isNullOrEmpty() -> " · " + java.lang.String.format(java.util.Locale.US, "%,d", a.text!!.length) + "자"
                    else -> ""
                }
                Text(chipLabel, color = NexusColors.Text, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier.size(22.dp).clip(CircleShape).bouncyClick { onRemove(a) },
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(Glyph.CLOSE, NexusColors.Faint, size = 11.dp) }
            }
        }
    }
}

/** 1.0.35 — 이미지 만들기 배지 옆 컴팩트 비율 칩 (1:1 · 16:9 · 9:16 · 4:3) */
@Composable
private fun CompactRatioChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier.clip(shape)
            .background(if (selected) NexusColors.Mist else NexusColors.Panel2)
            .border(0.6.dp, if (selected) NexusColors.Mist else NexusColors.Hairline, shape)
            .bouncyClick(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, color = if (selected) NexusColors.Bg else NexusColors.Dim,
            fontSize = 11.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
        )
    }
}

/**
 * 1.0.42 — 입력창 위 활성 능력 칩. 터치 영역을 28dp 로 넓히고 표준 clickable 로 즉시 반응하게.
 */
@Composable
private fun ActiveAbilityChip(glyph: Glyph, label: String, tint: Color = NexusColors.Mist, onRemove: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
            .padding(start = 11.dp, end = 3.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(glyph, tint, size = 12.dp)
        Spacer(Modifier.width(6.dp))
        Text(label, color = NexusColors.Text, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.width(2.dp))
        Box(
            Modifier.size(28.dp).clip(CircleShape).bouncyClick { onRemove() },
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.CLOSE, NexusColors.Dim, size = 10.dp) }
    }
}

/** 1.0.24 — `+` 도구 시트의 능력 토글 한 줄 (깊게 생각하기 · 코딩) */
@Composable
private fun AbilityToggleRow(glyph: Glyph, title: String, subtitle: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).bouncyClick(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(glyph, if (on) NexusColors.Mist else NexusColors.Dim, size = 20.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp)
            Text(subtitle, color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 1.dp))
        }
        Spacer(Modifier.width(10.dp))
        MiniSwitch(on)
    }
}

/** `+` 도구 시트의 한 줄 — 아이콘 박스·테두리 없이 글리프 + 제목 + 설명 (1.0.23 슬림) */
@Composable
private fun ToolRow(glyph: Glyph, title: String, subtitle: String, trailing: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).bouncyClick(onClick = onClick)
            .padding(horizontal = 2.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(glyph, NexusColors.Mist, size = 18.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp)
            Text(subtitle, color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 1.dp))
        }
        if (trailing != null) {
            Spacer(Modifier.width(10.dp))
            trailing()
        }
    }
}

/** 미니멀 토글 스위치 (모노크롬) */
@Composable
fun MiniSwitch(on: Boolean, modifier: Modifier = Modifier) {
    val bg by animateColorAsState(if (on) NexusColors.Mist else NexusColors.Panel3, NexusMotion.easeOut(200), label = "swBg")
    val knobX by animateDpAsState(if (on) 18.dp else 2.dp, NexusMotion.easeOut(220), label = "swKnob")
    Box(modifier.width(40.dp).height(24.dp).clip(RoundedCornerShape(50)).background(bg)) {
        Box(
            Modifier.offset(x = knobX, y = 2.dp).size(20.dp).clip(CircleShape)
                .background(if (on) NexusColors.Bg else NexusColors.Dim)
        )
    }
}

/** Claude식 왼쪽 사이드바: 새 대화 · 채팅 검색 · 음성 통화 · 작업공간 12대 메뉴 · 대화 목록 · 설정 (1.0.23) */
@Composable
fun ChatSidebar(
    sessions: List<ChatSession>,
    activeId: Long?,
    agentName: String,
    running: Boolean,
    onClose: () -> Unit,
    onNew: () -> Unit,
    onSearch: () -> Unit,
    onSelect: (ChatSession) -> Unit,
    onDelete: (Long) -> Unit,
    onOpen: (Screen) -> Unit,
    onCall: () -> Unit,
    activeScreen: Screen = Screen.HOME,
    loggedIn: Boolean = true,
    modifier: Modifier = Modifier,
) {
    // 1.0.104 — 불투명 검은 판 대신 깊은 반투명 글래스 시트 + 우측 미세 하이라이트 보더 + 둥근 선택 필
    Box(
        modifier.background(NexusColors.SidebarBg)
            .testTag("nox_sidebar")
            .semantics { contentDescription = "사이드바" }
            .drawBehind {
                // 우측 가장자리 미세 하이라이트 보더 (위 → 중간 → 아래 호흡)
                val w = 1.2.dp.toPx()
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.06f), Color.White.copy(alpha = 0.18f))
                    ),
                    topLeft = Offset(size.width - w, 0f),
                    size = androidx.compose.ui.geometry.Size(w, size.height),
                )
            }
            .border(0.5.dp, NexusColors.Hairline)
    ) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    agentName, color = NexusColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                )
                CircleButton(Glyph.CLOSE, onClose, size = 30.dp, bg = Color.Transparent, fg = NexusColors.Dim, iconSize = 15.dp, contentDescription = "사이드바 닫기", testTag = "nox_btn_sidebar_close")
            }
            Spacer(Modifier.height(6.dp))
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(1.dp),
                contentPadding = PaddingValues(bottom = 6.dp),
            ) {
                // ── 그룹 1: 대화 (새 대화 + 최근 대화 목록 — 모드 배지) ──
                item(key = "group-chat") { SectionLabel(SIDEBAR_GROUP_CHAT) }
                item(key = "chat-new") { SidebarRow(Glyph.PLUS, "새 대화", onClick = onNew) }
                item(key = "chat-search") { SidebarRow(Glyph.SEARCH, "채팅 검색", onClick = onSearch) }
                item(key = "chat-call") { SidebarRow(Glyph.PHONE, "음성 통화", onClick = onCall) }
                item(key = "chat-label") {
                    Spacer(Modifier.height(4.dp))
                    SectionLabel("최근 대화 · ${sessions.size}")
                }
                if (sessions.isEmpty()) {
                    item(key = "chat-empty") {
                        Text("아직 대화가 없어요", color = NexusColors.Dim, fontSize = 12.5.sp, modifier = Modifier.padding(start = 8.dp, top = 8.dp))
                    }
                } else {
                    itemsIndexed(sessions, key = { i, s -> "${s.id}_$i" }, contentType = { _, _ -> "session" }) { _, s ->
                        val active = s.id == activeId
                        Row(
                            Modifier.fillMaxWidth()
                                .then(
                                    if (active) Modifier.noxGlassSurface(RoundedCornerShape(50), tint = NexusColors.Mist.copy(alpha = 0.22f))
                                    else Modifier.clip(RoundedCornerShape(50))
                                )
                                .testTag("nox_session_${s.id}")
                                .semantics { contentDescription = "대화 ${s.title.ifBlank { ChatSession.DEFAULT_TITLE }}" }
                                .clickable { onSelect(s) }
                                .padding(start = 14.dp, end = 2.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    s.title.ifBlank { ChatSession.DEFAULT_TITLE },
                                    color = if (active) NexusColors.Text else NexusColors.Text.copy(alpha = 0.82f),
                                    fontSize = 13.5.sp, letterSpacing = (-0.1).sp, fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    Modifier.padding(top = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    val modeLabel = ChatSession.modeLabel(s.mode)
                                    if (s.isLocalOnly) ModePill("로컬 AI")
                                    if (modeLabel.isNotBlank()) ModePill(modeLabel)
                                    Text(ChatSession.timeLabel(s.updatedAt), color = NexusColors.Faint, fontSize = 11.sp)
                                }
                            }
                            Box(
                                Modifier.size(28.dp).clip(CircleShape).testTag("nox_btn_delete_session_${s.id}")
                                    .semantics { contentDescription = "대화 삭제" }.clickable(enabled = !running) {
                                    // 1.0.111 — 바로 지우지 않고 iOS 스타일 확인 팝업(취소 · 빨간 삭제)
                                    DeleteGuard.ask("대화를 삭제할까요?", "‘${s.title.ifBlank { ChatSession.DEFAULT_TITLE }}’ 대화가 목록에서 삭제돼요.") { onDelete(s.id) }
                                },
                                contentAlignment = Alignment.Center,
                            ) { GlyphIcon(Glyph.TRASH, NexusColors.Faint, size = 13.dp) }
                        }
                    }
                }

                // ── 그룹 2: 스튜디오 · 그룹 3: 에이전트 & 설정 ──
                if (loggedIn) {
                    sidebarGroups.forEach { group ->
                        item(key = "group-${group.title}") {
                            Spacer(Modifier.height(8.dp))
                            SectionLabel(group.title)
                        }
                        items(group.items, key = { "nav-" + it.screen.name }, contentType = { "nav" }) { item ->
                            SidebarRow(item.glyph, item.title, active = activeScreen == item.screen) { onOpen(item.screen) }
                        }
                    }
                } else {
                    // 1.0.66 — 게스트(로그아웃 · 첫 실행) 상태: 스튜디오/설정 메뉴 없이 기본 채팅 + 로그인/회원가입만
                    item(key = "guest-group-account") {
                        Spacer(Modifier.height(8.dp))
                        SectionLabel("계정")
                    }
                    item(key = "guest-login") {
                        SidebarRow(Glyph.CLOUD, "로그인 · 회원가입", active = activeScreen == Screen.CLOUD) { onOpen(Screen.CLOUD) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(0.5.dp).background(NexusColors.Hairline))
            if (loggedIn) SidebarThemeToggle()
            Text(
                if (loggedIn) "대화는 이 기기에 저장됩니다" else "로그인하면 이미지 · 동영상 · 설정이 열려요",
                color = NexusColors.Faint, fontSize = 10.5.sp,
                modifier = Modifier.padding(start = 8.dp, top = 1.dp, bottom = 1.dp),
            )
        }
    }
}

@Composable
private fun SidebarThemeToggle() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val app = ctx.applicationContext as? com.nexus.agent.NexusApp ?: return
    val ver by app.settings.version.collectAsState()
    val mode = remember(ver) { app.settings.themeMode }
    val dark = NexusColors.isDark
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(RoundedCornerShape(9.dp))
            .bouncyClick {
                // 다크 ↔ 라이트 즉시 전환 (시스템 모드였으면 반대 테마로 고정)
                app.settings.themeMode = if (dark) com.nexus.agent.data.Settings.THEME_LIGHT else com.nexus.agent.data.Settings.THEME_DARK
            }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(Glyph.SUN, NexusColors.Dim, size = 16.dp)
        Spacer(Modifier.width(11.dp))
        Text(
            if (dark) "라이트 모드로 전환" else "다크 모드로 전환",
            color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 13.sp, letterSpacing = (-0.1).sp, modifier = Modifier.weight(1f),
        )
        Text(
            com.nexus.agent.data.Settings.themeLabelOf(mode),
            color = NexusColors.Faint, fontSize = 10.5.sp,
        )
    }
}

@Composable
private fun SidebarRow(glyph: Glyph, title: String, enabled: Boolean = true, active: Boolean = false, testTag: String = "", onClick: () -> Unit) {
    // 1.0.119 [B-1] — 사이드바 항목 접근성 ID (제목으로 자동 부여 + 필요하면 testTag 로 덮어쓰기)
    val resolvedTag = testTag.ifBlank {
        when (title) {
            "새 대화" -> "nox_btn_sidebar_new_chat"
            "채팅 검색" -> "nox_btn_search"
            "음성 통화" -> "nox_btn_voice_call"
            "로그인 · 회원가입" -> "nox_btn_login_sidebar"
            "설정" -> "nox_btn_settings"
            else -> "nox_nav_" + title.lowercase().replace(' ', '_')
        }
    }
    val rowMod = if (active) {
        // 1.0.103 — 선택된 항목은 Liquid Glass 필 서피스 · 1.0.104 — 둥근 선택 필(pill)
        Modifier.noxGlassSurface(RoundedCornerShape(50), tint = NexusColors.Mist.copy(alpha = 0.20f))
    } else Modifier
    Row(
        Modifier.fillMaxWidth().then(rowMod).then(if (active) Modifier else Modifier.clip(RoundedCornerShape(50)))
            .noxA11y(resolvedTag, title)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(glyph, if (active) NexusColors.Text else if (enabled) NexusColors.Dim else NexusColors.Faint, size = 17.dp)
        Spacer(Modifier.width(11.dp))
        Text(
            title, color = if (active) NexusColors.Text else if (enabled) NexusColors.Text.copy(alpha = 0.9f) else NexusColors.Faint,
            fontSize = 13.5.sp, letterSpacing = (-0.1).sp, fontWeight = if (active) FontWeight.Medium else FontWeight.Normal, modifier = Modifier.weight(1f),
        )
    }
}

/** 상단 가운데: 지금 쓰는 AI 엔진 (테두리·배경 없이 글자 + 화살표만). 누르면 자동/특정 모델을 고른다. */
@Composable
fun ModelChip(activity: MainActivity) {
    val app = activity.app
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    var open by remember { mutableStateOf(false) }
    val s = app.settings
    // 1.0.93 — 현재 대화방의 로컬 전용 여부: 상단 모델 메뉴에서 같은 방을 유지한 채 온라인↔로컬 전환
    val sessions by app.sessionStore.sessions.collectAsState()
    val activeId by app.agent.activeSessionId.collectAsState()
    val currentLocal = remember(sessions, activeId) { sessions.firstOrNull { it.id == activeId }?.isLocalOnly == true }
    val routingMode = remember(ver) { s.routingMode }
    val singleKey = remember(ver) { s.singleModelKey }
    // 1.0.42 — 후보 필터(디스크·키 확인)를 IO 로 빼고, 계산 중에는 이전 목록을 유지해 상단 모델명이 깜빡이지 않게
    var chain by remember { mutableStateOf<List<com.nexus.agent.ai.ChainItem>>(emptyList()) }
    LaunchedEffect(ver, keyVer, routingMode, singleKey) {
        chain = withContext(Dispatchers.IO) {
            runCatching {
                s.chain.filter { item -> app.catalog.provider(item.providerId)?.let { app.catalog.hasKey(it) } == true }
            }.getOrDefault(emptyList())
        }
    }
    val current = if (routingMode == "single") {
        chain.firstOrNull { it.key == singleKey }?.let { app.catalog.labelFor(it) } ?: "모델 선택"
    } else "자동"
    // 1.0.112 — ChatGPT 식 중앙 모델 필: 지금 쓰는 모델/자동을 글자로 보여 주고 탭하면 모델 선택 드롭다운이 열린다
    val chipSrc = remember { MutableInteractionSource() }
    Box {
        Row(
            Modifier.height(40.dp).minimumInteractiveComponentSize()
                .noxGlassSurface(RoundedCornerShape(50), cornerRadius = 20.dp)
                .testTag("nox_btn_model_chip")
                .semantics { contentDescription = if (routingMode == "single") "모델 선택 · $current" else "모델 선택 · 자동" }
                .liquidPress(chipSrc, enabled = true) { open = true }
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlyphIcon(Glyph.SPARKLE, if (routingMode == "single") NexusColors.Text else NexusColors.Mist, size = 15.dp)
            Spacer(Modifier.width(6.dp))
            Text(current, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 150.dp))
            Spacer(Modifier.width(3.dp))
            GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 11.dp)
            if (chain.isEmpty()) {
                // API 키를 넣은 모델이 없으면 작은 빨간 점으로 상태를 알린다
                Box(Modifier.size(6.dp).padding(start = 4.dp).clip(CircleShape).background(NexusColors.Red))
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = RoundedCornerShape(18.dp), containerColor = NexusColors.Panel) {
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
            // 1.0.93 — 현재 대화를 그대로 유지하며 로컬 AI ↔ 온라인 AI 로 이어하기
            DropdownMenuItem(
                text = {
                    Column {
                        Text(if (currentLocal) OfflineChatPolicy.CONTINUE_ONLINE_LABEL else "현재 대화에서 로컬 AI로 이어하기", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(if (currentLocal) "같은 대화 맥락 그대로 온라인 모델로 답해요" else "기존 대화 맥락 그대로 오프라인 AI로 답해요", fontSize = 12.sp, color = NexusColors.Dim)
                    }
                },
                leadingIcon = { GlyphIcon(Glyph.CLOUD, NexusColors.Mist, size = 16.dp) },
                onClick = { app.agent.toggleCurrentChatLocal(!currentLocal); open = false },
            )
            DropdownMenuItem(
                text = {
                    Column {
                        Text(OfflineChatPolicy.NEW_LOCAL_CHAT_LABEL, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text("기존 대화와 분리된 새 로컬 AI 대화방을 열어요", fontSize = 12.sp, color = NexusColors.Dim)
                    }
                },
                leadingIcon = { GlyphIcon(Glyph.PLUS, NexusColors.Mist, size = 16.dp) },
                onClick = { app.agent.newLocalChat(); open = false },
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
