package com.nexus.agent.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.data.AgentGem
import com.nexus.agent.data.GemContext
import com.nexus.agent.data.GemKnowledge
import com.nexus.agent.data.GemPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.25 — 에이전트: 제미나이 Gem 스타일.
 * 에이전트마다 ① 무엇을 하는 역할인지(설명) ② 성격·지침(Instructions) ③ 참고 자료(텍스트·첨부 파일)
 * ④ 개별 권한 6종(웹 검색 · 화면 조작 · 파일 생성 · 예약·알람 · 원격 조종 · 이미지·동영상)을 따로 가진다.
 */
@Composable
fun AgentScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val gems by app.gems.items.collectAsState()
    var editingId by remember { mutableStateOf<String?>(null) }
    val editing = remember(gems, editingId) { gems.firstOrNull { it.id == editingId } }

    fun startChat(gem: AgentGem) {
        if (app.agent.newSession(gemId = gem.id)) {
            activity.toast("'${gem.name}' 에이전트와 새 대화를 시작했어요")
            go(Screen.HOME)
        } else activity.toast("작업 중에는 새 대화를 시작할 수 없어요")
    }

    if (editing != null) {
        GemEditor(
            activity = activity,
            gem = editing,
            go = go,
            onBack = { editingId = null },
            onStart = { startChat(editing) },
        )
    } else {
        AgentList(
            activity = activity,
            gems = gems,
            go = go,
            onNew = {
                val g = app.gems.create("새 에이전트")
                editingId = g.id
            },
            onEdit = { editingId = it.id },
            onDuplicate = { g ->
                val copy = app.gems.duplicate(g.id)
                if (copy != null) activity.toast("'${copy.name}' 복제본을 만들었어요")
            },
            onDelete = { g ->
                DeleteGuard.ask("에이전트를 삭제할까요?", "‘${g.name}’ 에이전트가 삭제돼요.") {
                    app.gems.delete(g.id)
                    activity.toast("'${g.name}' 에이전트를 삭제했어요")
                }
            },
            onStart = { startChat(it) },
        )
    }
}

@Composable
private fun AgentList(
    activity: MainActivity,
    gems: List<AgentGem>,
    go: (Screen) -> Unit,
    onNew: () -> Unit,
    onEdit: (AgentGem) -> Unit,
    onDuplicate: (AgentGem) -> Unit,
    onDelete: (AgentGem) -> Unit,
    onStart: (AgentGem) -> Unit,
) {
    val app = activity.app
    val activeGemId = app.agent.activeGem()?.id
    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader(
            "에이전트",
            "제미나이 Gem처럼 역할·성격·참고 자료·권한을 에이전트마다 따로 정해요. '대화 시작'을 누르면 그 에이전트와 새 채팅이 열려요.",
            trailing = { ClaudeButton("새 에이전트", onNew, compact = true, primary = true, glyph = Glyph.PLUS) },
        )
        if (gems.isEmpty()) {
            EmptyHint(
                Glyph.AGENT, "아직 에이전트가 없어요",
                "새 에이전트를 만들어 역할·성격·참고 자료·권한을 정해 보세요.",
                actionText = "새 에이전트 만들기", onAction = onNew,
            )
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(9.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 28.dp),
            ) {
                items(gems, key = { it.id }, contentType = { "agent-card" }) { g ->
                    AgentCard(
                        gem = g,
                        active = g.id == activeGemId,
                        onStart = { onStart(g) },
                        onEdit = { onEdit(g) },
                        onDuplicate = { onDuplicate(g) },
                        onDelete = { onDelete(g) },
                    )
                }
            }
        }
        DeviceAdvancedCard(activity, go)
    }
}

@Composable
private fun AgentCard(
    gem: AgentGem,
    active: Boolean,
    onStart: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().noxGlassSurface(RoundedCornerShape(14.dp), liteInScroll = true)
            .then(if (active) Modifier.border(0.9.dp, NexusColors.Mist.copy(alpha = 0.55f), RoundedCornerShape(14.dp)) else Modifier)
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(Glyph.AGENT, size = 36.dp, icon = 18.dp)
            Spacer(Modifier.width(11.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(gem.name, color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (active) Badge("대화 중", NexusColors.Mist)
                    if (gem.knowledgeItems.isNotEmpty()) Badge("참고 ${gem.knowledgeItems.size}", NexusColors.Dim)
                }
                if (gem.description.isNotBlank()) {
                    Text(gem.description, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
        if (gem.permissions.enabledLabels().isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                gem.permissions.enabledLabels().forEach { label -> Badge(label, NexusColors.Mist) }
            }
        }
        Spacer(Modifier.height(11.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
            ClaudeButton("대화 시작", onStart, primary = true, compact = true, glyph = Glyph.SPARKLE)
            ClaudeButton("편집", onEdit, compact = true, glyph = Glyph.PENCIL)
            ClaudeButton("복제", onDuplicate, compact = true, glyph = Glyph.COPY)
            ClaudeButton("삭제", onDelete, compact = true, glyph = Glyph.TRASH)
        }
    }
}

@Composable
private fun GemEditor(
    activity: MainActivity,
    gem: AgentGem,
    go: (Screen) -> Unit,
    onBack: () -> Unit,
    onStart: () -> Unit,
) {
    val app = activity.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(gem.id) { mutableStateOf(gem.name) }
    var description by remember(gem.id) { mutableStateOf(gem.description) }
    var instructions by remember(gem.id) { mutableStateOf(gem.instructions) }
    var knowledge by remember(gem.id) { mutableStateOf(gem.knowledgeItems) }
    var perms by remember(gem.id) { mutableStateOf(gem.permissions) }
    // 1.0.41 — Gem 전용 AI 모델 지정
    var preferredModelKey by remember(gem.id) { mutableStateOf(gem.preferredModelKey) }
    var modelDialog by remember(gem.id) { mutableStateOf(false) }
    val settingsVer by app.settings.version.collectAsState()
    val modelOptions = remember(settingsVer, gem.id) {
        val seen = HashSet<String>()
        val list = mutableListOf<Pair<String, String>>()
        app.settings.chain.forEach { item ->
            if (seen.add(item.key)) list += item.key to app.catalog.labelFor(item)
        }
        list
    }
    fun modelLabelOf(key: String): String {
        if (key.isBlank()) return "자동 (기본)"
        val providerId = key.substringBefore('/')
        val modelId = key.substringAfter('/', "")
        return runCatching { app.catalog.labelFor(ChainItem(providerId, modelId, vision = false)) }.getOrDefault(key)
    }
    var newTitle by remember(gem.id) { mutableStateOf("") }
    var newText by remember(gem.id) { mutableStateOf("") }
    var status by remember(gem.id) { mutableStateOf("") }
    // 1.0.37 — 명시적 [저장] 피드백: 누르면 "저장됐어요" 토스트 + 초록 배지
    var saved by remember(gem.id) { mutableStateOf(false) }

    fun save(silent: Boolean = false) {
        val updated = gem.copy(
            name = name.trim().ifBlank { "내 에이전트" },
            description = description.trim(),
            instructions = instructions.trim(),
            knowledgeItems = knowledge,
            permissions = perms,
            preferredModelKey = AgentGem.cleanPreferredModelKey(preferredModelKey),
        )
        app.gems.save(updated)
        name = updated.name
        if (!silent) { saved = true; status = "저장됐어요"; activity.toast("저장됐어요") }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val fileName = AttachmentReader.fileName(context, uri)
            scope.launch {
                val text = withContext(Dispatchers.IO) {
                    runCatching {
                        val ext = fileName.substringAfterLast('.', "").lowercase()
                        val textExt = ext in setOf("txt", "md", "markdown", "csv", "json", "xml", "html", "htm", "css", "js", "kt", "java", "py", "ts", "yaml", "yml", "log")
                        if (!textExt) return@runCatching null
                        context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { r ->
                            val buf = CharArray(GemKnowledge.MAX_TEXT)
                            val n = r.read(buf)
                            if (n > 0) String(buf, 0, n) else ""
                        }
                    }.getOrNull()
                }
                if (text.isNullOrBlank()) {
                    activity.toast("텍스트 문서만 참고 자료로 첨부할 수 있어요")
                } else {
                    knowledge = knowledge + GemKnowledge(
                        id = "k_" + System.currentTimeMillis(), title = fileName,
                        text = text, source = fileName, addedAt = System.currentTimeMillis(),
                    )
                    status = "'$fileName' 내용을 참고 자료에 넣었어요 (${text.length}자)"
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(RoundedCornerShape(50)).bouncyClick(onClick = { save(silent = true); onBack() }).padding(end = 10.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.BACK, NexusColors.Dim, size = 15.dp)
                Spacer(Modifier.width(6.dp))
                Text("에이전트 목록", color = NexusColors.Dim, fontSize = 12.5.sp)
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ClaudePageHeader("에이전트 편집", "역할·성격·참고 자료·권한을 정하면 이 에이전트와 대화할 때마다 그대로 적용돼요.")

            // ① 이름 + ② 무엇을 하는 에이전트인지
            ClaudeCard {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(AgentGem.MAX_NAME) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("① 에이전트 이름", fontSize = 12.sp) },
                    placeholder = { Text("에이전트 이름", fontSize = 12.5.sp) },
                    textStyle = NexusType.Body.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(9.dp))
                OutlinedTextField(
                    value = description, onValueChange = { description = it.take(AgentGem.MAX_DESC) },
                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 4,
                    label = { Text("② 무엇을 하는 에이전트인지 (역할 설명)", fontSize = 12.sp) },
                    placeholder = { Text("에이전트 설명", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                // 1.0.119 [P2] — 글자 수 카운터 (현재 / 최대): 잘림을 눈으로 바로 알 수 있게
                CharCountLabel(description.length, AgentGem.MAX_DESC, Modifier.fillMaxWidth().padding(top = 3.dp))
            }

            // ③ 지침·성격 (Instructions)
            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("③ 지침·성격 (Instructions)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                        Text("말투·성격·규칙·응답 방식을 적어 두면 시스템 프롬프트에 그대로 들어가요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = instructions, onValueChange = { instructions = it.take(AgentGem.MAX_INSTRUCTIONS) },
                    modifier = Modifier.fillMaxWidth(), minLines = 4, maxLines = 10,
                    placeholder = { Text("지침 (시스템 프롬프트)", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                // 1.0.119 [P2] — 지침 글자 수 카운터 (현재 / 최대)
                CharCountLabel(instructions.length, AgentGem.MAX_INSTRUCTIONS, Modifier.fillMaxWidth().padding(top = 3.dp))
            }

            // ③-b 전용 AI 모델 (1.0.41)
            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("③-b 전용 AI 모델", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                        Text("이 에이전트와 대화할 때 다른 모델보다 먼저 쓰는 AI 입니다. 자동(기본)이면 등록된 모델을 상황에 맞춰 자동 배정해요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)).background(NexusColors.Panel2)
                        .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(11.dp))
                        .bouncyClick { modelDialog = true }.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(modelLabelOf(preferredModelKey), color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (preferredModelKey.isBlank()) "상황에 맞춰 자동 배정" else preferredModelKey,
                            color = NexusColors.Faint, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 14.dp)
                }
                if (preferredModelKey.isNotBlank()) {
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Badge("전용 모델 지정됨", NexusColors.Mist)
                        TextButton(onClick = { preferredModelKey = "" }) { Text("자동으로 되돌리기", fontSize = 12.sp) }
                    }
                }
            }

            // ④ 참고 자료
            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("④ 참고 자료", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                        Text("직접 쓴 텍스트 메모나 기기에서 고른 텍스트 문서 내용을 넣어 둘 수 있어요 (${knowledge.size}개).", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                    ClaudeButton("파일 첨부", { runCatching { pickFile.launch(arrayOf("*/*")) } }, compact = true, glyph = Glyph.ATTACH)
                }
                if (status.isNotBlank()) { Spacer(Modifier.height(6.dp)); HintLine(status) }
                if (knowledge.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    knowledge.forEach { k ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(11.dp)).background(NexusColors.Panel2).padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            GlyphIcon(if (k.source == "직접 입력") Glyph.DOC else Glyph.ATTACH, NexusColors.Mist, size = 15.dp)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(k.title, color = NexusColors.Text, fontSize = 12.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${k.source} · ${k.text.length}자 · ${k.text.replace('\n', ' ').take(70)}", color = NexusColors.Faint, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            CircleButton(Glyph.TRASH, { knowledge = knowledge.filterNot { it.id == k.id } }, size = 28.dp, bg = NexusColors.Panel3, fg = NexusColors.Dim, iconSize = 13.dp)
                        }
                    }
                }
                Spacer(Modifier.height(9.dp))
                OutlinedTextField(
                    value = newTitle, onValueChange = { newTitle = it.take(80) },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("참고 자료 제목 (선택)", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = newText, onValueChange = { newText = it.take(GemKnowledge.MAX_TEXT) },
                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 6,
                    placeholder = { Text("참고 자료로 넣을 텍스트를 붙여넣거나 적어 주세요", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                // 1.0.119 [P2] — 참고 자료 글자 수 카운터 (현재 / 최대)
                CharCountLabel(newText.length, GemKnowledge.MAX_TEXT, Modifier.fillMaxWidth().padding(top = 3.dp))
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeButton("텍스트 추가", {
                        val t = newText.trim()
                        if (t.isNotEmpty()) {
                            knowledge = knowledge + GemKnowledge(
                                id = "k_" + System.currentTimeMillis(),
                                title = newTitle.trim().ifBlank { "메모" },
                                text = t, source = "직접 입력", addedAt = System.currentTimeMillis(),
                            )
                            newTitle = ""; newText = ""
                            status = "텍스트 참고 자료를 추가했어요"
                        }
                    }, compact = true, primary = true, glyph = Glyph.PLUS, enabled = newText.isNotBlank())
                    Text("추가한 자료는 대화할 때 참고 자료 블록으로 자동 주입돼요", color = NexusColors.Faint, fontSize = 11.sp, modifier = Modifier.weight(1f))
                }
            }

            // ⑤ 개별 권한 6종
            ClaudeCard {
                Text("⑤ 권한 설정 (에이전트별로 따로)", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Text("끈 권한의 기능은 프롬프트에서 빠지고 실행 단계에서도 차단돼 이 에이전트는 할 수 없어요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                Spacer(Modifier.height(6.dp))
                GemPermissions.LABELS.forEach { (key, label) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(label, color = NexusColors.Text, fontSize = 13.sp, letterSpacing = (-0.1).sp)
                            Text(GemPermissions.DETAILS[key].orEmpty(), color = NexusColors.Dim, fontSize = 11.5.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 1.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        NexusSwitch(perms.value(key)) { on -> perms = perms.with(key, on) }
                    }
                }
            }

            // 저장 · 시작
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                ClaudeButton("저장", { save() }, primary = true, glyph = Glyph.CHECK)
                ClaudeButton("저장하고 대화 시작", {
                    save(silent = true)
                    onStart()
                }, glyph = Glyph.SPARKLE)
                ClaudeButton("취소", { onBack() }, compact = true)
                if (saved) Badge("저장됐어요", NexusColors.Green)
            }

            DeviceAdvancedCard(activity, go)
        }
    }

    if (modelDialog) {
        AlertDialog(
            onDismissRequest = { modelDialog = false },
            confirmButton = { TextButton(onClick = { modelDialog = false }) { Text("닫기") } },
            title = { Text("전용 AI 모델 고르기 (${modelOptions.size}개 등록됨)") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    item(key = "auto") {
                        Column(Modifier.fillMaxWidth().clickable {
                            preferredModelKey = ""
                            modelDialog = false
                        }.padding(vertical = 9.dp)) {
                            Text("자동 (기본)", color = NexusColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                            Text("등록된 모델을 상황에 맞춰 자동 배정", color = NexusColors.Dim, fontSize = 11.5.sp)
                        }
                        HorizontalDivider(color = NexusColors.Line)
                    }
                    val options = if (preferredModelKey.isNotBlank() && modelOptions.none { it.first == preferredModelKey }) {
                        modelOptions + (preferredModelKey to modelLabelOf(preferredModelKey))
                    } else modelOptions
                    items(options, key = { it.first }, contentType = { "model-option" }) { (key, label) ->
                        Column(Modifier.fillMaxWidth().clickable {
                            preferredModelKey = key
                            modelDialog = false
                        }.padding(vertical = 9.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(label, color = NexusColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, modifier = Modifier.weight(1f, fill = false))
                                if (key == preferredModelKey) Badge("선택됨", NexusColors.Mist)
                            }
                            Text(key, color = NexusColors.Dim, fontSize = 11.5.sp)
                        }
                        HorizontalDivider(color = NexusColors.Line)
                    }
                }
            },
        )
    }
}

/** 맨 아래 접이식: 기존 화면 조작 접근성 상태 & 기기 제어 설정 링크(Screen.DEVICE · Screen.PREFS) 유지 */
@Composable
private fun DeviceAdvancedCard(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val connected by NexusAccessibilityService.connected.collectAsState()
    val state by app.agent.state.collectAsState()
    val ver by app.settings.version.collectAsState()
    val pluginStates by app.plugins.states.collectAsState()
    val s = remember(ver) { app.settings }
    val stepOn = remember(pluginStates) { app.plugins.isEnabled("screen_agent") }
    var open by remember { mutableStateOf(false) }

    ClaudeCard {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonoIconBox(Glyph.TOUCH, size = 32.dp, icon = 16.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("화면 조작 접근성 · 기기 제어 설정", color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.2).sp)
                StatusDot(connected, if (connected) "접근성 연결됨 · 화면을 읽고 누를 수 있어요" else "화면 제어 권한이 꺼져 있어요")
            }
            GlyphIcon(Glyph.DOWN, NexusColors.Dim, size = 15.dp, modifier = Modifier.rotate(if (open) 180f else 0f))
        }
        AnimatedVisibility(visible = open, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
            Column(Modifier.padding(top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("화면 조작 에이전트", color = NexusColors.Text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    NexusSwitch(stepOn) { app.plugins.setEnabled("screen_agent", it) }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    when {
                        state.running -> "지금 작업 중 · ${state.status}"
                        state.lastStatus == "done" -> "마지막 작업 완료 · ${state.requestSummary.ifBlank { state.goal }.take(80)}"
                        state.lastStatus == "failed" -> "마지막 작업 실패 · ${state.requestSummary.ifBlank { state.goal }.take(80)}"
                        else -> "대기 중이에요. 채팅에서 \"유튜브 열어서 ○○ 검색해줘\"처럼 시켜 보세요."
                    },
                    color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp,
                )
                Spacer(Modifier.height(8.dp))
                AgentToggle("화면 캡처 이미지 보내기", "비전 모델일 때 현재 화면 이미지를 함께 봐요", s.sendScreenshot) { s.sendScreenshot = it }
                AgentToggle("작업 중 플로팅 패널", "다른 앱 위에 진행 상황과 긴급 중지 버튼을 띄워요", s.showOverlay) { s.showOverlay = it }
                AgentToggle("작업이 끝나면 NOX로 돌아오기", null, s.returnToAppWhenDone) { s.returnToAppWhenDone = it }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("화면 제어 권한", { go(Screen.DEVICE) }, compact = true, primary = !connected, glyph = Glyph.TOUCH)
                    ClaudeButton("성격·음성·동작 설정", { go(Screen.PREFS) }, compact = true, glyph = Glyph.WAVE)
                    ClaudeButton("작업 단계", { go(Screen.TASKS) }, compact = true, glyph = Glyph.LIST)
                    ClaudeButton("음성 통화", { activity.startVoiceCall() }, compact = true, glyph = Glyph.PHONE)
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
