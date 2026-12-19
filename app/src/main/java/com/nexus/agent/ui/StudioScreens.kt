package com.nexus.agent.ui

import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.21 — Claude 앱처럼 정돈한 작업공간 (코딩 작업실 · 아티팩트 보관함).
 * 얇은 1dp 보더 · 16dp 라운드 카드 · 같은 색 토큰(NexusColors) · 같은 헤더를 쓴다.
 */
@Composable
fun StudioScreen(activity: MainActivity, screen: Screen, go: (Screen) -> Unit) {
    val context = LocalContext.current
    val draft = remember(screen) { StudioHandoff.peek() }
    var source by remember(screen) { mutableStateOf(draft?.source ?: defaultSource(screen)) }
    var artifactName by remember(screen) { mutableStateOf(draft?.name ?: if (screen == Screen.CODE) "untitled.html" else "") }
    var preview by remember(screen) { mutableStateOf(draft?.preview ?: false) }
    var status by remember { mutableStateOf(if (draft != null) "${draft.name} 불러옴" else "") }
    var attached by remember { mutableStateOf<List<Pair<String, Uri>>>(emptyList()) }
    var artifacts by remember { mutableStateOf(emptyList<File>()) }

    fun refresh() { artifacts = listArtifacts(context) }
    LaunchedEffect(screen) {
        if (draft != null) StudioHandoff.clear()
        refresh()
    }

    fun save() {
        if (source.isBlank()) { status = "저장할 내용이 없어요"; return }
        artifactName = saveArtifact(context, artifactName, source)
        refresh()
        status = "저장됨"
    }

    fun openFileInEditor(f: File) {
        val text = runCatching { f.readText() }.getOrNull() ?: return
        StudioHandoff.put(StudioDraft(f.name, text, preview = isPreviewableExt(f.extension.lowercase())))
        go(Screen.CODE)
    }

    fun openDraftInEditor() {
        StudioHandoff.put(StudioDraft(artifactName, source, preview = true))
        go(Screen.CODE)
    }

    fun openPreview(f: File) {
        val text = runCatching { f.readText() }.getOrNull() ?: return
        artifactName = f.name
        source = text
        preview = true
        status = "${f.name} 미리보기"
    }

    fun deleteArtifact(f: File) {
        runCatching { f.delete() }
        if (artifactName == f.name) { preview = false; artifactName = ""; source = "" }
        refresh()
        status = "삭제됨"
    }

    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "첨부 파일"
            attached = attached + (name to uri)
            if (screen == Screen.CODE) {
                val text = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
                if (!text.isNullOrBlank()) {
                    source = text
                    artifactName = name
                    preview = false
                    status = "$name 불러옴"
                }
            }
        }
    }

    when (screen) {
        Screen.CODE -> Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ClaudePageHeader(
                "아티팩트 편집",
                "채팅의 아티팩트 카드에서 연 코드를 편집하고 앱 안에서 바로 실행해요.",
                trailing = { if (status.isNotBlank()) Badge(status, NexusColors.Green) },
            )
            ClaudeCard {
                OutlinedTextField(
                    value = artifactName, onValueChange = { artifactName = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("파일 이름") },
                    shape = RoundedCornerShape(12.dp),
                    colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    ClaudeButton("파일 열기", { openFile.launch(arrayOf("text/*", "application/javascript", "application/json")) }, primary = false, glyph = Glyph.ARTIFACT)
                    ClaudeButton("저장", { save() }, primary = false)
                    ClaudeButton("실행", { preview = true; status = "실행 결과" }, primary = true, glyph = Glyph.SPARKLE)
                }
            }

            // 편집기 카드
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(NexusColors.Panel)
                    .border(1.dp, NexusColors.Line, RoundedCornerShape(16.dp))
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.CODE, NexusColors.Accent, size = 16.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        artifactName.ifBlank { "untitled.html" }, color = NexusColors.Text, fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                    )
                    Text("${source.count { it == '\n' } + 1}줄", color = NexusColors.Faint, fontSize = 11.sp)
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(NexusColors.Line))
                Box(Modifier.fillMaxWidth().height(320.dp).background(Color(0xFF0A0D16)).padding(14.dp)) {
                    BasicTextField(
                        value = source, onValueChange = { source = it },
                        modifier = Modifier.fillMaxSize(),
                        textStyle = TextStyle(color = Color(0xFFE1E7F2), fontSize = 13.sp, lineHeight = 20.sp, fontFamily = FontFamily.Monospace),
                        cursorBrush = SolidColor(NexusColors.Mist),
                    )
                }
            }

            if (preview) {
                ClaudeCard(padding = 12.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlyphIcon(Glyph.SPARKLE, NexusColors.Mist, size = 15.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("실행 결과", color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        ClaudeButton("닫기", { preview = false }, primary = false, compact = true)
                    }
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, NexusColors.Line, RoundedCornerShape(12.dp))) {
                        WebPreview(previewHtml(source, artifactName), Modifier.fillMaxWidth().height(420.dp))
                    }
                }
            }

            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("첨부 파일", color = NexusColors.Text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            if (attached.isEmpty()) "문서·코드 파일을 열어 내용을 불러올 수 있어요" else "${attached.size}개 첨부됨",
                            color = NexusColors.Dim, fontSize = 12.sp,
                        )
                    }
                    ClaudeButton("파일 첨부", { openFile.launch(arrayOf("*/*")) }, primary = false)
                }
                attached.forEach { (name, _) ->
                    Text(
                        "• $name", color = NexusColors.Dim, fontSize = 12.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }

        Screen.ARTIFACTS -> Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ClaudePageHeader(
                "아티팩트 보관함",
                "저장한 코드와 실행 결과물을 다시 열어 실행하거나 편집할 수 있어요.",
                trailing = { if (artifacts.isNotEmpty()) Badge("${artifacts.size}개", NexusColors.Accent) },
            )

            if (preview && artifactName.isNotBlank() && source.isNotBlank()) {
                ClaudeCard(padding = 12.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlyphIcon(Glyph.ARTIFACT, NexusColors.Cyan, size = 15.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            artifactName, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        )
                        ClaudeButton("편집", { openDraftInEditor() }, primary = false, compact = true, glyph = Glyph.CODE)
                        Spacer(Modifier.width(6.dp))
                        ClaudeButton("닫기", { preview = false }, primary = false, compact = true)
                    }
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).border(1.dp, NexusColors.Line, RoundedCornerShape(12.dp))) {
                        WebPreview(previewHtml(source, artifactName), Modifier.fillMaxWidth().height(420.dp))
                    }
                }
            }

            if (artifacts.isEmpty()) {
                ClaudeCard {
                    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel2)
                                .border(1.dp, NexusColors.Line, RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center,
                        ) { GlyphIcon(Glyph.ARTIFACT, NexusColors.Dim, size = 24.dp) }
                        Spacer(Modifier.height(12.dp))
                        Text("아직 저장된 아티팩트가 없어요", color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "채팅에서 코드가 담긴 아티팩트 카드를 열면 여기에 모여요.\n코딩은 일반 채팅의 능력이에요 — 채팅에서 \"코딩해줘\"라고 말하거나\n사이드바 `</> 코딩`으로 새 코딩 채팅을 시작하세요.",
                            color = NexusColors.Dim, fontSize = 12.sp, textAlign = TextAlign.Center, lineHeight = 18.sp,
                        )
                        Spacer(Modifier.height(14.dp))
                        ClaudeButton("새 코딩 채팅 시작", {
                            activity.app.settings.codingMode = true
                            if (!activity.app.agent.state.value.running) activity.app.agent.newSession()
                            go(Screen.HOME)
                        }, primary = false, glyph = Glyph.CODE)
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    artifacts.forEach { f ->
                        val ext = f.extension.lowercase()
                        val canPreview = isPreviewableExt(ext)
                        ClaudeCard(padding = 14.dp) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(NexusColors.Cyan.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center,
                                ) { GlyphIcon(if (canPreview) Glyph.ARTIFACT else Glyph.CODE, NexusColors.Cyan, size = 20.dp) }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        f.name, color = NexusColors.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        "${artifactKind(ext, "")} · ${formatBytes(f.length())} · ${dateLabel(f.lastModified())}",
                                        color = NexusColors.Dim, fontSize = 11.sp, maxLines = 1,
                                    )
                                }
                                if (canPreview) {
                                    ClaudeButton("미리보기", { openPreview(f) }, primary = true, compact = true)
                                    Spacer(Modifier.width(6.dp))
                                }
                                ClaudeButton("편집", { openFileInEditor(f) }, primary = false, compact = true)
                                Spacer(Modifier.width(4.dp))
                                CircleButton(Glyph.TRASH, { deleteArtifact(f) }, size = 34.dp, bg = NexusColors.Panel2, fg = NexusColors.Dim, iconSize = 15.dp)
                            }
                        }
                    }
                }
            }
        }

        else -> Unit
    }
}

@Composable
private fun WebPreview(html: String, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.useWideViewPort = true
                webViewClient = WebViewClient()
            }
        },
        update = { view ->
            // 같은 HTML 이면 다시 그리지 않는다 (입력할 때마다 새로고침하던 문제 방지)
            if (view.tag != html) {
                view.tag = html
                view.loadDataWithBaseURL("https://nexus.local/", html, "text/html", "UTF-8", null)
            }
        },
    )
}

private fun dateLabel(ms: Long): String = SimpleDateFormat("MM-dd HH:mm", Locale.KOREAN).format(Date(ms))

private fun defaultSource(screen: Screen): String = when (screen) {
    Screen.CODE -> """<!doctype html>
<html lang="ko">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>NOX Artifact</title>
<style>body{font-family:system-ui;background:#10131c;color:#f5f5f7;padding:24px}button{padding:10px 16px;border:0;border-radius:12px;background:#8c9eff;font-weight:600}</style></head>
<body><h1>Hello, NOX</h1><p>HTML과 JavaScript 결과물을 이곳에서 실행할 수 있습니다.</p><button onclick="document.querySelector('p').textContent='JavaScript 실행 성공!'">테스트</button></body></html>""".trimIndent()
    else -> ""
}

private fun previewHtml(src: String, name: String): String {
    val lower = src.trimStart().lowercase()
    return when {
        name.endsWith(".html", true) || name.endsWith(".htm", true) ||
            lower.startsWith("<!doctype", true) || lower.startsWith("<html", true) -> src
        name.endsWith(".svg", true) || lower.startsWith("<svg", true) ->
            """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body{margin:0;height:100%;display:grid;place-items:center;background:#0b0e17}svg{max-width:96vw;max-height:92vh}</style></head><body>$src</body></html>"""
        name.endsWith(".css", true) ->
            """<!doctype html><html><head><meta charset="utf-8"><style>$src</style></head><body style="font-family:system-ui;background:#10131c;color:#f5f5f7;padding:24px"><h1>CSS 미리보기</h1><p>스타일시트가 적용되었습니다.</p><button>버튼</button></body></html>"""
        else -> """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head><body style="font-family:monospace;padding:16px;background:#0b0e17;color:#f5f5f7"><pre id="out"></pre><script>
try { ${src} ; document.getElementById('out').textContent += '\n\n[JavaScript 실행 완료]'; }
catch(e) { document.getElementById('out').textContent = e.stack || String(e); }
</script></body></html>"""
    }
}
