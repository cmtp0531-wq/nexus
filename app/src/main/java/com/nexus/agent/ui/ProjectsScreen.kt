package com.nexus.agent.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.data.Project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 1.0.23 — 프로젝트: 주제별 폴더(이름 · 지시사항 시스템 프롬프트 · 참고 자료 파일) */
@Composable
fun ProjectsScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val projects by app.projects.items.collectAsState()
    var selectedId by remember { mutableStateOf<Long?>(null) }
    val selected = remember(projects, selectedId) { projects.firstOrNull { it.id == selectedId } }

    if (selected != null) {
        ProjectDetail(activity, selected, go, onBack = { selectedId = null })
    } else {
        var creating by remember { mutableStateOf(false) }
        var newName by remember { mutableStateOf("") }
        var newInstructions by remember { mutableStateOf("") }
        Column(Modifier.fillMaxSize()) {
            ClaudePageHeader(
                "프로젝트",
                "주제별 폴더에 지시사항과 참고 자료를 넣어 두면, 그 안에서 시작한 대화에 자동으로 적용돼요.",
                trailing = {
                    if (projects.isNotEmpty()) ClaudeButton(if (creating) "닫기" else "새 프로젝트", { creating = !creating }, compact = true, primary = !creating, glyph = Glyph.PLUS)
                },
            )
            if (creating || projects.isEmpty()) {
                ClaudeCard {
                    Text("새 프로젝트 만들기", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = newName, onValueChange = { newName = it.take(40) },
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("프로젝트 이름", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(7.dp))
                    OutlinedTextField(
                        value = newInstructions, onValueChange = { newInstructions = it.take(4000) },
                        modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
                        placeholder = { Text("지시사항 (시스템 프롬프트)", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    // 1.0.119 [P2] — 글자 수 카운터 (현재 / 최대 4000): 저장 때 잘림을 바로 알 수 있게
                    CharCountLabel(newInstructions.length, 4000, Modifier.fillMaxWidth().padding(top = 3.dp))
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClaudeButton("프로젝트 만들기", {
                            if (newName.isBlank()) activity.toast("프로젝트 이름을 적어 주세요")
                            else {
                                val p = app.projects.create(newName, newInstructions)
                                newName = ""; newInstructions = ""; creating = false
                                selectedId = p.id
                            }
                        }, primary = true, glyph = Glyph.PROJECT, enabled = newName.isNotBlank())
                        Text("만든 뒤 참고 자료 파일을 붙일 수 있어요", color = NexusColors.Faint, fontSize = 11.5.sp)
                    }
                }
            }
            if (projects.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                EmptyHint(Glyph.PROJECT, "아직 프로젝트가 없어요", "과목·주제별로 프로젝트를 만들고\n지시사항과 참고 자료를 넣어 두면 매 대화에 자동으로 적용돼요.")
            } else {
                LazyColumn(
                    Modifier.fillMaxSize().padding(top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    items(projects, key = { it.id }) { p ->
                        ProjectRow(p) { selectedId = p.id }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectRow(p: Project, onClick: () -> Unit) {
    val fmt = remember { SimpleDateFormat("M월 d일 HH:mm", Locale.KOREAN) }
    Row(
        Modifier.fillMaxWidth().noxGlassSurface(RoundedCornerShape(13.dp))
            .clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MonoIconBox(Glyph.PROJECT, size = 34.dp, icon = 17.dp)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "지시사항 ${p.instructions.length}자 · 참고 자료 ${p.files.size}개 · ${fmt.format(Date(p.updatedAt))}",
                color = NexusColors.Faint, fontSize = 11.5.sp, maxLines = 1, modifier = Modifier.padding(top = 2.dp),
            )
            if (p.instructions.isNotBlank()) {
                Text(p.instructions, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
            }
        }
        Spacer(Modifier.width(8.dp))
        GlyphIcon(Glyph.CHEVRON, NexusColors.Faint, size = 14.dp)
    }
}

@Composable
private fun ProjectDetail(activity: MainActivity, project: Project, go: (Screen) -> Unit, onBack: () -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(project.id) { mutableStateOf(project.name) }
    var instructions by remember(project.id) { mutableStateOf(project.instructions) }
    var status by remember { mutableStateOf("") }

    // 이름·지시사항은 입력이 멈추면 0.4초 뒤 저장한다
    LaunchedEffect(name) {
        delay(400)
        val cur = app.projects.items.value.firstOrNull { it.id == project.id } ?: return@LaunchedEffect
        if (name.trim().isNotBlank() && name.trim() != cur.name) app.projects.update(cur.copy(name = name))
    }
    LaunchedEffect(instructions) {
        delay(400)
        val cur = app.projects.items.value.firstOrNull { it.id == project.id } ?: return@LaunchedEffect
        if (instructions != cur.instructions) app.projects.update(cur.copy(instructions = instructions))
    }

    val addFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val fileName = AttachmentReader.fileName(context, uri)
            scope.launch {
                status = "참고 자료를 넣는 중…"
                val saved = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
                        app.projects.addFile(project.id, fileName, bytes)
                    }.getOrNull()
                }
                status = if (saved != null) "'$saved' 자료를 프로젝트에 넣었어요" else "파일을 넣지 못했어요"
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = onBack).padding(end = 10.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                GlyphIcon(Glyph.BACK, NexusColors.Dim, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text("프로젝트 목록", color = NexusColors.Dim, fontSize = 12.5.sp)
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ClaudeCard {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(40) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("프로젝트 이름", fontSize = 12.sp) },
                    textStyle = NexusType.Body.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(9.dp))
                OutlinedTextField(
                    value = instructions, onValueChange = { instructions = it.take(4000) },
                    modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 8,
                    label = { Text("지시사항 (시스템 프롬프트)", fontSize = 12.sp) },
                    placeholder = { Text("이 프로젝트의 모든 대화에 자동으로 적용돼요", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                // 1.0.119 [P2] — 지시사항 글자 수 카운터 (현재 / 최대)
                CharCountLabel(instructions.length, 4000, Modifier.fillMaxWidth().padding(top = 3.dp))
                Spacer(Modifier.height(11.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeButton("이 프로젝트에서 새 대화", {
                        if (app.agent.newSession(project.id)) go(Screen.HOME) else activity.toast("작업 중에는 새 대화를 시작할 수 없어요")
                    }, primary = true, glyph = Glyph.PLUS)
                    ClaudeButton("삭제", {
                        DeleteGuard.ask("프로젝트를 삭제할까요?", "‘${project.name}’ 프로젝트가 삭제돼요.") {
                            app.projects.delete(project.id)
                            activity.toast("프로젝트를 삭제했어요")
                            onBack()
                        }
                    }, compact = true, glyph = Glyph.TRASH)
                }
            }
            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("참고 자료", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                        Text("파일을 넣어 두면 이 프로젝트 대화의 맥락으로 자동 첨부돼요 (텍스트 파일은 내용까지, 나머지는 이름만).", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                    ClaudeButton("파일 추가", { runCatching { addFile.launch(arrayOf("*/*")) } }, compact = true, glyph = Glyph.ATTACH)
                }
                if (status.isNotBlank()) { Spacer(Modifier.height(6.dp)); HintLine(status) }
                if (project.files.isEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("아직 참고 자료가 없어요.", color = NexusColors.Faint, fontSize = 12.sp)
                } else {
                    Spacer(Modifier.height(8.dp))
                    project.files.forEach { f ->
                        val file = app.projects.fileOf(project, f)
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            GlyphIcon(Glyph.DOC, NexusColors.Mist, size = 15.dp)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f, color = NexusColors.Text, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(formatBytes(if (file.isFile) file.length() else 0L), color = NexusColors.Faint, fontSize = 11.sp)
                            }
                            CircleButton(Glyph.TRASH, { app.projects.removeFile(project.id, f) }, size = 28.dp, bg = NexusColors.Panel2, fg = NexusColors.Dim, iconSize = 13.dp)
                        }
                    }
                }
            }
        }
    }
}
