package com.nexus.agent.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexus.agent.agent.LibraryMime
import com.nexus.agent.agent.VideoEditor
import com.nexus.agent.data.LibraryItem
import com.nexus.agent.data.LibraryKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun kindGlyph(kind: LibraryKind): Glyph = when (kind) {
    LibraryKind.VIDEO -> Glyph.VIDEO
    LibraryKind.IMAGE -> Glyph.LIBRARY
    LibraryKind.DOCUMENT -> Glyph.DOC
    LibraryKind.FILE -> Glyph.ATTACH
}

private fun libDate(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.KOREAN).format(Date(ms))

/** 1.0.23 — 라이브러리: 사용자가 준 자료·첨부 + AI가 만든 코딩 외 결과물(이미지·동영상·문서 등) */
@Composable
fun LibraryScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val items by app.library.items.collectAsState()
    var filter by remember { mutableStateOf<LibraryKind?>(null) }
    var openId by remember { mutableStateOf<Long?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = AttachmentReader.fileName(context, uri)
            val mime = context.contentResolver.getType(uri).orEmpty()
            scope.launch {
                busy = true; status = "파일을 가져오는 중…"
                val item = withContext(Dispatchers.IO) {
                    runCatching {
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return@runCatching null
                        app.library.addBytes(bytes, name, "가져온 자료", mime = mime, allowAny = true)
                    }.getOrNull()
                }
                status = if (item != null) "${item.name} — 라이브러리에 저장했어요" else "파일을 가져오지 못했어요"
                busy = false
            }
        }
    }

    val shown = remember(items, filter) { if (filter == null) items else items.filter { it.kind == filter } }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader(
            "라이브러리",
            "AI에게 준 자료·첨부 파일과 AI가 만든 이미지·동영상·문서를 한곳에 모아요. 코딩 결과물은 아티팩트 보관함에 따로 모여요.",
            trailing = {
                ClaudeButton("파일 가져오기", { runCatching { importLauncher.launch(arrayOf("*/*")) } }, compact = true, glyph = Glyph.ATTACH, enabled = !busy)
            },
        )
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            SlimChip("전체 ${items.size}", filter == null) { filter = null; openId = null }
            LibraryKind.values().forEach { k ->
                val n = items.count { it.kind == k }
                if (n > 0) SlimChip("${k.label} $n", filter == k) { filter = k; openId = null }
            }
            if (items.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                ClaudeButton("아티팩트 보관함", { go(Screen.ARTIFACTS) }, compact = true, glyph = Glyph.ARTIFACT)
            }
        }
        if (status.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            HintLine(status)
        }
        Spacer(Modifier.height(8.dp))
        if (shown.isEmpty()) {
            EmptyHint(
                Glyph.LIBRARY,
                if (filter == null) "아직 라이브러리가 비어 있어요" else "${filter!!.label}이(가) 없어요",
                "채팅에서 파일을 첨부하거나, 동영상·이미지 탭에서 만들면\n여기에 자동으로 모여요.",
                "동영상 만들기", { go(Screen.VIDEO) },
            )
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 28.dp),
            ) {
                items(shown, key = { it.id }) { item ->
                    val open = openId == item.id
                    LibraryCard(
                        item = item,
                        open = open,
                        onToggle = { openId = if (open) null else item.id },
                        onShare = {
                            val file = app.library.fileOf(item)
                            if (!VideoEditor.shareFile(context, file, item.mime.ifBlank { LibraryMime.of(item.name) })) activity.toast("공유할 앱이 없어요")
                        },
                        onDelete = { DeleteGuard.ask("라이브러리 항목을 삭제할까요?", "‘${item.name}’ 파일이 라이브러리에서 삭제돼요.") { app.library.delete(item.id); if (open) openId = null } },
                        onOpen = {
                            val file = app.library.fileOf(item)
                            if (!VideoEditor.openFile(context, file, item.mime.ifBlank { LibraryMime.of(item.name) })) activity.toast("열 수 있는 앱이 없어요")
                        },
                        onSave = {
                            val file = app.library.fileOf(item)
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) { VideoEditor.exportToDownloads(context, file) }
                                status = msg
                            }
                        },
                        onEditVideo = { go(Screen.VIDEO) },
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryCard(
    item: LibraryItem,
    open: Boolean,
    onToggle: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onOpen: () -> Unit,
    onSave: () -> Unit,
    onEditVideo: () -> Unit,
) {
    val app = androidx.compose.ui.platform.LocalContext.current.let { ctx -> (ctx.applicationContext as com.nexus.agent.NexusApp) }
    val file = app.library.fileOf(item)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(NexusColors.Panel)
            .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(13.dp))
            .clickable(onClick = onToggle).padding(11.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MonoIconBox(kindGlyph(item.kind), size = 32.dp, icon = 16.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(item.name, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.15).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${item.source} · ${formatBytes(item.sizeBytes)} · ${libDate(item.createdAt)}", color = NexusColors.Faint, fontSize = 11.5.sp, maxLines = 1)
            }
            ClaudeButton(if (open) "닫기" else "보기", onToggle, compact = true, primary = open)
            Spacer(Modifier.width(4.dp))
            ClaudeButton("공유", onShare, compact = true, glyph = Glyph.SHARE)
            Spacer(Modifier.width(4.dp))
            CircleButton(Glyph.TRASH, onDelete, size = 30.dp, bg = NexusColors.Panel2, fg = NexusColors.Dim, iconSize = 13.dp)
        }
        if (open && file.isFile) {
            Spacer(Modifier.height(9.dp))
            when (item.kind) {
                LibraryKind.VIDEO -> {
                    VideoPlayer(file, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color.Black))
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("동영상 탭에서 편집·피드백", onEditVideo, compact = true, glyph = Glyph.SCISSORS)
                        ClaudeButton("저장", onSave, compact = true, glyph = Glyph.DOWNLOAD)
                    }
                }
                LibraryKind.IMAGE -> {
                    ImagePreview(file, Modifier.fillMaxWidth().height(230.dp).clip(RoundedCornerShape(10.dp)))
                    if (item.prompt.isNotBlank()) {
                        Text(item.prompt, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 7.dp))
                    }
                }
                else -> {
                    if (item.prompt.isNotBlank()) Text(item.prompt, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp)
                    Spacer(Modifier.height(7.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("다른 앱으로 열기", onOpen, compact = true, glyph = Glyph.DOC)
                        ClaudeButton("저장", onSave, compact = true, glyph = Glyph.DOWNLOAD)
                    }
                }
            }
        }
    }
}
