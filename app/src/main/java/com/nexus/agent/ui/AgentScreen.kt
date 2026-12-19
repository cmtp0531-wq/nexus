package com.nexus.agent.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.NexusAccessibilityService

/** 1.0.23 — 에이전트: 화면 조작 에이전트의 상태·권한·동작 설정을 한곳에서 */
@Composable
fun AgentScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val state by app.agent.state.collectAsState()
    val connected by NexusAccessibilityService.connected.collectAsState()
    val ver by app.settings.version.collectAsState()
    val pluginStates by app.plugins.states.collectAsState()
    val s = remember(ver) { app.settings }
    val stepOn = remember(pluginStates) { app.plugins.isEnabled("screen_agent") }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader("에이전트", "태블릿 화면을 읽고 앱을 직접 조작하는 실행 에이전트예요. 말로 시키면 단계를 나눠 스스로 실행해요.")
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoIconBox(Glyph.AGENT, size = 36.dp, icon = 18.dp)
                    Spacer(Modifier.width(11.dp))
                    Column(Modifier.weight(1f)) {
                        Text("화면 조작 에이전트", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                        Spacer(Modifier.height(3.dp))
                        StatusDot(connected, if (connected) "접근성 연결됨 · 화면을 읽고 누를 수 있어요" else "화면 제어 권한이 꺼져 있어요")
                    }
                    NexusSwitch(stepOn) { app.plugins.setEnabled("screen_agent", it) }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    when {
                        state.running -> "지금 작업 중 · ${state.status}"
                        state.lastStatus == "done" -> "마지막 작업 완료 · ${state.requestSummary.ifBlank { state.goal }.take(80)}"
                        state.lastStatus == "failed" -> "마지막 작업 실패 · ${state.requestSummary.ifBlank { state.goal }.take(80)}"
                        else -> "대기 중이에요. 채팅에서 \"유튜브 열어서 ○○ 검색해줘\"처럼 시켜 보세요."
                    },
                    color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp,
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("화면 제어 권한", { go(Screen.DEVICE) }, compact = true, primary = !connected, glyph = Glyph.TOUCH)
                    ClaudeButton("작업 단계", { go(Screen.TASKS) }, compact = true, glyph = Glyph.LIST)
                    ClaudeButton("음성 통화", { activity.startVoiceCall() }, compact = true, glyph = Glyph.PHONE)
                }
            }

            ClaudeCard {
                Text("동작 설정", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Spacer(Modifier.height(4.dp))
                AgentToggle("화면 캡처 이미지 보내기", "비전 모델일 때 현재 화면 이미지를 함께 봐요", s.sendScreenshot) { s.sendScreenshot = it }
                AgentToggle("작업 중 플로팅 패널", "다른 앱 위에 진행 상황과 긴급 중지 버튼을 띄워요", s.showOverlay) { s.showOverlay = it }
                AgentToggle("작업이 끝나면 NOX로 돌아오기", null, s.returnToAppWhenDone) { s.returnToAppWhenDone = it }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("최대 단계 ${s.maxSteps} · 화면 대기 ${s.settleMs}ms", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                    ClaudeButton("성격·동작 설정", { go(Screen.PREFS) }, compact = true, glyph = Glyph.WAVE)
                }
            }

            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("최근 작업 단계", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp, modifier = Modifier.weight(1f))
                    if (state.steps.isNotEmpty()) Badge("${state.steps.size}단계", NexusColors.Mist)
                }
                Spacer(Modifier.height(8.dp))
                if (state.steps.isEmpty()) {
                    Text("아직 실행한 작업이 없어요.", color = NexusColors.Faint, fontSize = 12.sp)
                } else {
                    state.steps.takeLast(5).forEach { st ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(9.dp)).background(NexusColors.Panel2).padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            GlyphIcon(if (st.ok) Glyph.CHECK else Glyph.CLOSE, if (st.ok) NexusColors.Green else NexusColors.Amber, size = 13.dp, modifier = Modifier.padding(top = 2.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${st.n}. ${st.action}", color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (st.thought.isNotBlank()) Text(st.thought, color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val obs = st.observation.replace('\n', ' ').trim()
                                if (obs.isNotBlank()) Text(obs.take(110), color = NexusColors.Faint, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentToggle(title: String, sub: String?, value: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = NexusColors.Text, fontSize = 13.sp, letterSpacing = (-0.1).sp)
            if (sub != null) Text(sub, color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 1.dp))
        }
        Spacer(Modifier.width(8.dp))
        NexusSwitch(value) { onChange(it) }
    }
}
