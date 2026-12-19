package com.nexus.agent.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.BuildConfig
import com.nexus.agent.agent.NexusAccessibilityService

/** 설정 첫 화면: Claude 톤 카드로 묶은 깔끔한 목록 (1.0.21) */
@Composable
fun SettingsHub(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val connected by NexusAccessibilityService.connected.collectAsState()
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val memory by app.memory.items.collectAsState()
    val history by app.history.items.collectAsState()
    val account by app.sync.account.collectAsState()
    val remoteTrusted by app.sync.remoteTrusted.collectAsState()
    val engine = remember(ver, keyVer) {
        val n = app.router.candidates().size
        when {
            n == 0 -> "키 필요"
            app.settings.routingMode == "single" -> app.router.candidates().firstOrNull()?.let { app.catalog.labelFor(it) }?.take(22) ?: "단일"
            else -> "자동 · ${n}개"
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ClaudePageHeader("설정", "계정·AI 엔진·권한·대화 설정을 한곳에서 정리해요.")
        GroupBox {
            GroupRow(
                Glyph.CLOUD, NexusColors.Cyan, "구글 계정 · 동기화 · 원격 제어",
                when {
                    account == null -> "로그인 필요"
                    remoteTrusted -> account!!.email.substringBefore('@') + " · 인증됨"
                    else -> account!!.email.substringBefore('@')
                },
            ) { go(Screen.CLOUD) }
            GroupRow(Glyph.SPARKLE, NexusColors.Accent, "AI 엔진", engine) { go(Screen.MODELS) }
            GroupRow(
                Glyph.TOUCH, if (connected) NexusColors.Green else NexusColors.Red,
                "화면 제어 권한", if (connected) "켜짐" else "꺼짐", divider = false,
            ) { go(Screen.DEVICE) }
        }
        GroupBox {
            GroupRow(Glyph.WAVE, NexusColors.Amber, "에이전트 이름·성격·음성", "${app.settings.agentNameOr()} · ${app.settings.personalityLabel()}") { go(Screen.PREFS) }
            GroupRow(Glyph.BOOK, NexusColors.Violet, "기억", "${memory.size}개") { go(Screen.MEMORY) }
            GroupRow(Glyph.CLOCK, NexusColors.Cyan, "작업 기록", "${history.size}개") { go(Screen.HISTORY) }
            GroupRow(Glyph.LIST, NexusColors.Dim, "최근 작업 단계", divider = false) { go(Screen.TASKS) }
        }
        Spacer(Modifier.height(18.dp))
        Text(
            "NOX ${BuildConfig.VERSION_NAME}",
            color = NexusColors.Faint, fontSize = 12.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 24.dp),
        )
    }
}
