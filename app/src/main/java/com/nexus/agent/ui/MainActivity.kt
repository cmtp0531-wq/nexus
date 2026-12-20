package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.IntOffset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.Role
import com.nexus.agent.voice.SpeechInput
import com.nexus.agent.voice.SpeechTuning

/** 화면 목록. depth 는 전환 애니메이션 방향을 정하는 데 쓴다. (1.0.23 — 12대 메뉴) */
enum class Screen(val title: String, val depth: Int) {
    HOME("NOX", 0),
    SETTINGS("설정", 1),
    MODELS("AI 엔진", 2),
    DEVICE("권한", 2),
    PREFS("음성·동작", 2),
    MEMORY("기억", 2),
    HISTORY("기록", 2),
    TASKS("작업 단계", 2),
    CLOUD("구글 계정 · 원격 제어", 2),
    CODE("아티팩트 편집", 1),
    ARTIFACTS("아티팩트 보관함", 1),
    SEARCH("채팅 검색", 1),
    PROJECTS("프로젝트", 1),
    LIBRARY("라이브러리", 1),
    VIDEO("동영상", 1),
    IMAGE("이미지", 1),
    AGENT("에이전트", 1),
    SCHEDULES("예약", 1),
    PLUGINS("플러그인", 1),
    // 1.0.34 — 젠스파크식 멀티 에이전트 협업실
    AUTOMATION("자동화", 1);

    val parent: Screen get() = when (this) {
        HOME, SETTINGS, CODE, ARTIFACTS, SEARCH, PROJECTS, LIBRARY, VIDEO, IMAGE, AGENT, SCHEDULES, PLUGINS, AUTOMATION -> HOME
        else -> SETTINGS
    }
}

class MainActivity : ComponentActivity() {

    val app: NexusApp get() = application as NexusApp

    /** 화면이 다시 보일 때마다 올라간다 (권한 상태 새로 읽기용) */
    val resumeTick = mutableIntStateOf(0)
    val listening = mutableStateOf(false)
    val partial = mutableStateOf("")
    /** 마이크 소리 크기 0~1 */
    val level = mutableFloatStateOf(0f)
    /** 1.0.22 — 전체 화면 라이브 음성 통화 상태 */
    val callActive = mutableStateOf(false)
    val callMuted = mutableStateOf(false)
    val callNotice = mutableStateOf("")
    /** 1.0.24 — 라이브 통화 + 카메라 통합: 카메라가 켜져 있는지와 지금 비추는 화면의 최신 고해상도 JPEG 프레임(Base64) */
    val callCameraOn = mutableStateOf(false)
    @Volatile var callFrameJpegB64: String? = null

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private lateinit var speech: SpeechInput
    private var pendingListen = false

    /**
     * 1.0.28 — 오류·발화 뒤 자동 재시작 예약.
     * 새 startListening() · stopListening() · endVoiceCall() 때 반드시 취소해
     * Speaker.listenRequests 와 onError 타이머가 겹쳐 마이크가 두 번 켜지는 현상을 막는다.
     */
    private val restartListenRunnable = Runnable { restartListeningIfAllowed() }

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && pendingListen) startListening()
        else if (!granted) toast("마이크 권한이 없어 음성 입력을 쓸 수 없습니다")
        pendingListen = false
    }

    val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        resumeTick.intValue++
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        speech = SpeechInput(
            this,
            onPartial = { partial.value = it },
            onResult = { text ->
                partial.value = ""; callNotice.value = ""
                cancelRestartListen()
                // 1.0.22 — 라이브 통화 중에는 짧은 구어체 답변 경로로 보낸다
                // 1.0.24 — 통화 중 카메라가 켜져 있으면 그 순간의 고해상도 프레임을 함께 보내 비전 모델이 책·문제를 읽게 한다
                if (callActive.value) app.agent.submitVoice(text, if (callCameraOn.value) callFrameJpegB64 else null) else app.agent.submit(text)
            },
            onListening = { listening.value = it },
            onError = { msg, code ->
                partial.value = ""; level.floatValue = 0f
                val silence = SpeechTuning.isSilenceError(code)
                val fatal = SpeechTuning.isFatalBindingError(code)
                if (callActive.value) {
                    // 1.0.28 — 치명적 바인딩 오류(ERROR_RECOGNIZER_BUSY / ERROR_CLIENT)는 인식기를 버리고(destroy → null)
                    //           여유 있는 지연(750ms) 뒤 새로 시작한다.
                    //           ERROR_NO_MATCH / ERROR_SPEECH_TIMEOUT 은 오류 알림 없이 조용히 다시 듣는다.
                    if (fatal) speech.reset()
                    callNotice.value = if (silence) "" else msg
                    val delayMs = when {
                        fatal -> RETRY_DELAY_FATAL_MS
                        silence -> RETRY_DELAY_SILENCE_MS
                        else -> RETRY_DELAY_ERROR_MS
                    }
                    if (canAutoRestart()) scheduleRestartListen(delayMs)
                } else app.agent.addChat(ChatItem(Role.SYSTEM, msg))
            },
            onLevel = { level.floatValue = it },
        )
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            NexusTheme {
                LaunchedEffect(Unit) {
                    app.speaker.listenRequests.collect { if (!callMuted.value) startListening() }
                }
                NexusRoot(this)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumeTick.intValue++
        app.router.prewarm()
        app.sync.onForeground()
    }

    override fun onDestroy() {
        cancelRestartListen()
        speech.destroy()
        super.onDestroy()
    }

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun cancelRestartListen() {
        mainHandler.removeCallbacks(restartListenRunnable)
    }

    /** 1.0.28 — 자동 재시작 공통 조건: 통화 중 · 음소거 아님 · 연속 대화 · 발화 중 아님 · 에이전트 실행 중 아님 */
    private fun canAutoRestart(): Boolean =
        callActive.value && !callMuted.value && app.settings.continuousVoice &&
            !app.speaker.speaking.value && !app.agent.state.value.running

    private fun scheduleRestartListen(delayMs: Long) {
        mainHandler.removeCallbacks(restartListenRunnable)
        mainHandler.postDelayed(restartListenRunnable, delayMs)
    }

    private fun restartListeningIfAllowed() {
        if (!canAutoRestart()) return
        if (listening.value || speech.isListeningOrStarting) return
        startListening()
    }

    fun startListening() {
        // 1.0.28 — 예약된 자동 재시작이 겹치지 않도록 항상 먼저 취소한다
        cancelRestartListen()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingListen = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        // 1.0.28 — 이미 시작 중이거나 듣는 중이면 중복으로 마이크를 켜지 않는다
        if (speech.isListeningOrStarting) return
        app.speaker.stop()
        partial.value = ""
        app.router.prewarm()
        speech.start()
    }

    fun stopListening() {
        cancelRestartListen()
        speech.stop()
    }

    /** 1.0.22 — 라이브 음성 통화 열기: 전체 화면 전화 UI + 바로 듣기 시작 */
    fun startVoiceCall() {
        cancelRestartListen()
        speech.cancel()
        callActive.value = true
        callMuted.value = false
        callNotice.value = ""
        callCameraOn.value = false
        callFrameJpegB64 = null
        app.voiceCallActive = true
        startListening()
    }

    /** 통화 종료: 마이크·음성 출력·카메라 프레임 모두 정리 */
    fun endVoiceCall() {
        cancelRestartListen()
        callActive.value = false
        callMuted.value = false
        callCameraOn.value = false
        callFrameJpegB64 = null
        app.voiceCallActive = false
        callNotice.value = ""
        runCatching { speech.cancel() }
        app.speaker.stop()
    }

    /** 음소거 토글: 끄면 마이크를 멈추고, 켜면 다시 듣기 시작 */
    fun toggleCallMute() {
        callMuted.value = !callMuted.value
        cancelRestartListen()
        if (callMuted.value) {
            speech.cancel()
        } else {
            callNotice.value = ""
            startListening()
        }
    }

    companion object {
        /** 1.0.28 — 자동 재시작 지연: 치명적 바인딩 오류는 바인딩이 풀릴 시간을 두고 여유 있게 */
        const val RETRY_DELAY_FATAL_MS = 750L
        const val RETRY_DELAY_SILENCE_MS = 300L
        const val RETRY_DELAY_ERROR_MS = 600L
    }
}

@Composable
fun NexusRoot(activity: MainActivity) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    // 어디서 왔는지 — 사이드바에서 홈 → 원격 조종으로 바로 들어온 경우 뒤로 가면 홈으로 돌아간다 (1.0.21)
    var prev by rememberSaveable { mutableStateOf(Screen.HOME) }
    val go: (Screen) -> Unit = { target ->
        if (target != screen) {
            prev = screen
            screen = target
        }
    }
    val back: () -> Unit = {
        val target = if (prev != screen) prev else screen.parent
        prev = Screen.HOME
        screen = target
    }
    BackHandler(enabled = screen != Screen.HOME) { back() }
    Box(Modifier.fillMaxSize().background(NexusColors.Bg)) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                val forward = targetState.depth > initialState.depth
                val slide = NexusMotion.easeOut<IntOffset>(360)
                val fadeInSpec = tween<Float>(280, easing = NexusMotion.EaseOut)
                val fadeOutSpec = tween<Float>(200, easing = NexusMotion.EaseOut)
                val scaleSpec = tween<Float>(320, easing = NexusMotion.EaseOut)
                if (forward) {
                    (slideInHorizontally(slide) { it / 3 } + fadeIn(fadeInSpec)) togetherWith
                        (slideOutHorizontally(slide) { -it / 10 } + fadeOut(fadeOutSpec) + scaleOut(scaleSpec, 0.96f))
                } else {
                    (slideInHorizontally(slide) { -it / 10 } + fadeIn(fadeInSpec) + scaleIn(scaleSpec, 0.96f)) togetherWith
                        (slideOutHorizontally(slide) { it / 3 } + fadeOut(fadeOutSpec))
                }
            },
            label = "nav",
        ) { s ->
            val parent = if (prev != s) prev else s.parent
            if (s == Screen.HOME) HomeScreen(activity, go)
            else SubPage(s, parent, onBack = back) {
                when (s) {
                    Screen.SETTINGS -> SettingsHub(activity, go)
                    Screen.MODELS -> ModelsScreen(activity)
                    Screen.DEVICE -> DeviceScreen(activity)
                    Screen.PREFS -> SettingsScreen(activity)
                    Screen.MEMORY -> MemoryScreen(activity)
                    Screen.HISTORY -> HistoryScreen(activity, go)
                    Screen.TASKS -> TasksScreen(activity)
                    Screen.CLOUD -> CloudScreen(activity)
                    Screen.CODE -> StudioScreen(activity, s, go)
                    Screen.ARTIFACTS -> StudioScreen(activity, s, go)
                    Screen.SEARCH -> SearchScreen(activity, go)
                    Screen.PROJECTS -> ProjectsScreen(activity, go)
                    Screen.LIBRARY -> LibraryScreen(activity, go)
                    Screen.VIDEO -> VideoScreen(activity, go)
                    Screen.IMAGE -> ImageScreen(activity, go)
                    Screen.AGENT -> AgentScreen(activity, go)
                    Screen.SCHEDULES -> SchedulesScreen(activity, go)
                    Screen.PLUGINS -> PluginsScreen(activity, go)
                    Screen.AUTOMATION -> AutomationScreen(activity, go)
                    Screen.HOME -> {}
                }
            }
        }
        // 1.0.34 — 클로드 스타일 전체화면 아티팩트 뷰어 (어느 화면 위에도 바로 덮는다 — 화면 이동 없음)
        ArtifactSheet.request?.let { req ->
            ArtifactViewerOverlay(req) { ArtifactSheet.close() }
        }
        // 1.0.36 — 뷰어의 [AI로 수정] 으로 코딩 모드가 시작되면 홈 채팅으로 이동해 진행 상황을 보여 준다
        LaunchedEffect(ArtifactSheet.goHomeSignal) {
            if (ArtifactSheet.goHomeSignal > 0 && screen != Screen.HOME) {
                prev = Screen.HOME
                screen = Screen.HOME
            }
        }
    }
}

/** 하위 화면 틀: 왼쪽 위 둥근 뒤로 가기 + 가운데 정렬된 본문 */
@Composable
fun SubPage(screen: Screen, parent: Screen, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 14.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = onBack).padding(end = 10.dp, top = 1.dp, bottom = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(34.dp).clip(CircleShape).background(NexusColors.Panel2)
                        .border(0.6.dp, NexusColors.Hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(Glyph.BACK, NexusColors.Text, size = 16.dp) }
                Spacer(Modifier.width(9.dp))
                Text(
                    if (parent == Screen.HOME) "홈" else parent.title,
                    color = NexusColors.Text.copy(alpha = 0.85f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp,
                )
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 880.dp).fillMaxSize().padding(horizontal = 20.dp)) { content() }
        }
    }
}
