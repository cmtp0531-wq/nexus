package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.data.RepeatMode
import com.nexus.agent.data.Schedule
import com.nexus.agent.data.ScheduleMath
import com.nexus.agent.schedule.ScheduleAlarm
import kotlinx.coroutines.launch

/**
 * 1.0.23 — 예약: 지정 시각에 알림 + 백그라운드 실행, 결과는 '예약 · 제목' 대화방에 남는다.
 * 1.0.24 — 예약은 채팅 안 능력(자연어 create/list/delete_schedule)으로 동작하고, 이 화면은 설정 안에서 목록 확인·켜고 끄기·삭제를 하는 관리 화면이다.
 */
@Composable
fun SchedulesScreen(activity: MainActivity, go: (Screen) -> Unit = {}) {
    val app = activity.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by app.schedules.items.collectAsState()

    var title by remember { mutableStateOf("") }
    var prompt by remember { mutableStateOf("") }
    var hourText by remember { mutableStateOf("07") }
    var minuteText by remember { mutableStateOf("00") }
    var repeat by remember { mutableStateOf(RepeatMode.DAILY) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun ensureNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            runCatching { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    fun add() {
        val h = hourText.trim().toIntOrNull()
        val m = minuteText.trim().toIntOrNull()
        if (h == null || h !in 0..23 || m == null || m !in 0..59) { activity.toast("시(0~23)와 분(0~59)을 숫자로 적어 주세요"); return }
        if (prompt.isBlank()) { activity.toast("실행할 내용을 적어 주세요"); return }
        ensureNotifPermission()
        val s = app.schedules.add(title, prompt, h, m, repeat)
        ScheduleAlarm.ensureChannel(context)
        ScheduleAlarm.schedule(context, s)
        title = ""; prompt = ""
        activity.toast("예약 추가 · 다음 실행: ${ScheduleMath.nextRunLabel(s.nextRunAt, s.repeat)}")
    }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader(
            "예약",
            "채팅에서 \"매일 밤 9시 반에 영단어 테스트 해줘\"처럼 말하면 바로 예약돼요. 여기서는 등록된 예약을 확인하고 켜고 끄거나 삭제할 수 있어요.",
            trailing = { ClaudeButton("채팅에 말하기", { go(Screen.HOME) }, compact = true) },
        )
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item(key = "form") {
                ClaudeCard {
                    Text("새 예약", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = title, onValueChange = { title = it.take(40) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("제목", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(7.dp))
                    OutlinedTextField(
                        value = prompt, onValueChange = { prompt = it.take(2000) },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
                        placeholder = { Text("실행할 내용 (프롬프트)", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    // 1.0.119 [P2] — 예약 프롬프트 글자 수 카운터 (현재 / 최대 2000): 저장 때 잘림을 바로 알 수 있게
                    CharCountLabel(prompt.length, 2000, Modifier.fillMaxWidth().padding(top = 3.dp))
                    Spacer(Modifier.height(9.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = hourText, onValueChange = { v -> hourText = v.filter { it.isDigit() }.take(2) },
                            modifier = Modifier.width(64.dp), singleLine = true,
                            placeholder = { Text("07", fontSize = 13.sp) }, textStyle = NexusType.Body.copy(color = NexusColors.Text),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                        )
                        Text("시", color = NexusColors.Dim, fontSize = 12.5.sp, modifier = Modifier.padding(horizontal = 5.dp))
                        OutlinedTextField(
                            value = minuteText, onValueChange = { v -> minuteText = v.filter { it.isDigit() }.take(2) },
                            modifier = Modifier.width(64.dp), singleLine = true,
                            placeholder = { Text("00", fontSize = 13.sp) }, textStyle = NexusType.Body.copy(color = NexusColors.Text),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(10.dp), colors = claudeFieldColors(),
                        )
                        Text("분", color = NexusColors.Dim, fontSize = 12.5.sp, modifier = Modifier.padding(start = 5.dp))
                        Spacer(Modifier.weight(1f))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            RepeatMode.values().forEach { r -> SlimChip(r.label, repeat == r) { repeat = r } }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClaudeButton("예약 추가", { add() }, primary = true, glyph = Glyph.SCHEDULE, enabled = prompt.isNotBlank())
                        Text("시각이 되면 알림 후 백그라운드에서 실행돼요 (배터리 절약 모드에선 몇 분 늦을 수 있어요)", color = NexusColors.Faint, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.weight(1f))
                    }
                }
            }
            if (items.isEmpty()) {
                item(key = "empty") {
                    EmptyHint(Glyph.SCHEDULE, "아직 예약이 없어요", "매일 아침 날씨 요약, 평일 저녁 숙제 체크처럼\n정해 둔 시각에 실행할 일을 등록해 보세요.")
                }
            }
            items(items, key = { it.id }) { s ->
                ScheduleCard(activity, s) {
                    scope.launch {
                        activity.toast("예약을 지금 실행해요…")
                        val res = app.agent.runSchedule(s)
                        val next = app.schedules.recordRun(s.id, res)
                        if (next != null) ScheduleAlarm.schedule(context, next)
                        ScheduleAlarm.notify(context, (s.id % 100_000).toInt() + 2, "예약 완료 · ${s.title}", res.take(300))
                        activity.toast("예약 실행 완료 — '예약 · ${s.title}' 대화방에 저장했어요")
                    }
                }
            }
        }
    }
}

@Composable
private fun ScheduleCard(activity: MainActivity, s: Schedule, onRunNow: () -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().noxGlassSurface(RoundedCornerShape(13.dp)).padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.SCHEDULE, size = 34.dp, icon = 17.dp)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(s.title, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Badge(if (s.enabled) "켜짐" else "꺼짐", if (s.enabled) NexusColors.Mist else NexusColors.Faint)
                }
                val nextLabel = if (s.enabled) "다음 ${ScheduleMath.nextRunLabel(s.nextRunAt, s.repeat)}" else "꺼져 있어요"
                Text(
                    "${ScheduleMath.timeText(s)} · ${ScheduleMath.repeatText(s)} · $nextLabel",
                    color = NexusColors.Dim, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            NexusSwitch(s.enabled) { on ->
                val updated = s.copy(enabled = on, nextRunAt = if (on) ScheduleMath.nextRun(s.copy(enabled = true), System.currentTimeMillis()) ?: 0L else 0L)
                app.schedules.update(updated)
                val cur = app.schedules.find(s.id) ?: updated
                ScheduleAlarm.schedule(context, cur)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(s.prompt, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (s.lastRunAt > 0L) {
            Text(
                "최근 실행 ${ScheduleMath.nextRunLabel(s.lastRunAt, s.repeat).substringBefore(" ·")} · ${s.lastResult.take(120)}",
                color = NexusColors.Faint, fontSize = 11.5.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            ClaudeButton("지금 실행", onRunNow, compact = true, glyph = Glyph.PLAY)
            ClaudeButton("삭제", {
                DeleteGuard.ask("예약을 삭제할까요?", "이 예약이 취소되고 삭제돼요.") {
                    ScheduleAlarm.cancel(context, s.id)
                    app.schedules.delete(s.id)
                }
            }, compact = true, glyph = Glyph.TRASH)
        }
    }
}
