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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.Role
import com.nexus.agent.voice.SpeechInput

/** 화면 목록. depth 는 전환 애니메이션 방향을 정하는 데 쓴다. */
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
    CHAT("일반 채팅", 1),
    ASSISTANT("AI 비서", 1),
    CODE("코딩 작업실", 1),
    IMAGE("이미지 제작", 1),
    ARTIFACTS("아티팩트 보관함", 1),
    CAMERA("라이브 카메라", 1),
    REMOTE("원격 조종 작업공간", 1);

    val parent: Screen get() = when (this) {
        HOME, SETTINGS, CHAT, ASSISTANT, CODE, IMAGE, ARTIFACTS, CAMERA, REMOTE -> HOME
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

    private lateinit var speech: SpeechInput
    private var pendingListen = false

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
            onResult = { text -> partial.value = ""; app.agent.submit(text) },
            onListening = { listening.value = it },
            onError = { msg -> partial.value = ""; level.floatValue = 0f; app.agent.addChat(ChatItem(Role.SYSTEM, msg)) },
            onLevel = { level.floatValue = it },
        )
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            NexusTheme {
                LaunchedEffect(Unit) {
                    app.speaker.listenRequests.collect { startListening() }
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
        speech.destroy()
        super.onDestroy()
    }

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    fun startListening() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingListen = true
            micPermission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        app.speaker.stop()
        partial.value = ""
        app.router.prewarm()
        speech.start()
    }

    fun stopListening() = speech.stop()
}

@Composable
fun NexusRoot(activity: MainActivity) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    BackHandler(enabled = screen != Screen.HOME) { screen = screen.parent }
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
            if (s == Screen.HOME) HomeScreen(activity) { screen = it }
            else SubPage(s, onBack = { screen = s.parent }) {
                when (s) {
                    Screen.SETTINGS -> SettingsHub(activity) { screen = it }
                    Screen.MODELS -> ModelsScreen(activity)
                    Screen.DEVICE -> DeviceScreen(activity)
                    Screen.PREFS -> SettingsScreen(activity)
                    Screen.MEMORY -> MemoryScreen(activity)
                    Screen.HISTORY -> HistoryScreen(activity) { screen = it }
                    Screen.TASKS -> TasksScreen(activity)
                    Screen.CLOUD -> CloudScreen(activity)
                    Screen.CHAT -> StudioScreen(activity, s)
                    Screen.ASSISTANT -> StudioScreen(activity, s)
                    Screen.CODE -> StudioScreen(activity, s)
                    Screen.IMAGE -> StudioScreen(activity, s)
                    Screen.ARTIFACTS -> StudioScreen(activity, s)
                    Screen.CAMERA -> CameraLiveScreen(activity)
                    Screen.REMOTE -> CloudScreen(activity)
                    Screen.HOME -> {}
                }
            }
        }
    }
}

/** 하위 화면 틀: 왼쪽 위 둥근 뒤로 가기 + 가운데 정렬된 본문 */
@Composable
fun SubPage(screen: Screen, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = onBack).padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(NexusColors.Panel2), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.BACK, NexusColors.Text, size = 18.dp)
                }
                Spacer(Modifier.width(10.dp))
                Text(screen.parent.title.let { if (screen.parent == Screen.HOME) "홈" else it }, color = NexusColors.Accent, fontSize = 16.sp)
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 880.dp).fillMaxSize().padding(horizontal = 20.dp)) { content() }
        }
    }
}
