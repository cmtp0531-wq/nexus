package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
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

enum class Screen(val icon: String, val label: String) {
    HOME("◎", "홈"),
    TASKS("☰", "작업"),
    MODELS("✦", "AI 모델"),
    DEVICE("▣", "기기"),
    MEMORY("◈", "기억"),
    HISTORY("↺", "기록"),
    SETTINGS("⚙", "설정"),
}

class MainActivity : ComponentActivity() {

    val app: NexusApp get() = application as NexusApp

    /** 화면이 다시 보일 때마다 올라간다 (권한 상태 새로 읽기용) */
    val resumeTick = mutableIntStateOf(0)
    val listening = mutableStateOf(false)
    val partial = mutableStateOf("")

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
            onError = { msg -> partial.value = ""; app.agent.addChat(ChatItem(Role.SYSTEM, "🎤 $msg")) },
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
        speech.start()
    }

    fun stopListening() = speech.stop()
}

@Composable
fun NexusRoot(activity: MainActivity) {
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    Box(Modifier.fillMaxSize().background(NexusColors.Bg).safeDrawingPadding()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 720.dp
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    NavigationRail(containerColor = NexusColors.Panel, modifier = Modifier.fillMaxHeight()) {
                        Text(
                            "NEXUS", color = NexusColors.Cyan, fontWeight = FontWeight.Black, fontSize = 15.sp,
                            modifier = Modifier.padding(vertical = 14.dp)
                        )
                        Screen.entries.forEach { s ->
                            NavigationRailItem(
                                selected = s == screen,
                                onClick = { screen = s },
                                icon = { Text(s.icon, fontSize = 20.sp) },
                                label = { Text(s.label, fontSize = 12.sp) },
                            )
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 20.dp, vertical = 12.dp)) {
                        ScreenContent(screen, activity) { screen = it }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        ScreenContent(screen, activity) { screen = it }
                    }
                    NavigationBar(containerColor = NexusColors.Panel) {
                        Screen.entries.forEach { s ->
                            NavigationBarItem(
                                selected = s == screen,
                                onClick = { screen = s },
                                icon = { Text(s.icon, fontSize = 18.sp) },
                                label = { Text(s.label, fontSize = 10.sp) },
                                alwaysShowLabel = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenContent(screen: Screen, activity: MainActivity, go: (Screen) -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) {
        when (screen) {
            Screen.HOME -> HomeScreen(activity, go)
            Screen.TASKS -> TasksScreen(activity)
            Screen.MODELS -> ModelsScreen(activity)
            Screen.DEVICE -> DeviceScreen(activity)
            Screen.MEMORY -> MemoryScreen(activity)
            Screen.HISTORY -> HistoryScreen(activity, go)
            Screen.SETTINGS -> SettingsScreen(activity)
        }
    }
}
