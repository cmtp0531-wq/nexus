package com.nexus.agent.ui

import android.content.Context
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.style.TextOverflow
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.Role
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private fun studioCard(): Modifier = Modifier
    .fillMaxWidth()
    .background(NexusColors.Panel, RoundedCornerShape(22.dp))
    .border(1.dp, NexusColors.Line, RoundedCornerShape(22.dp))
    .padding(16.dp)

@Composable
fun StudioScreen(activity: MainActivity, screen: Screen) {
    val context = LocalContext.current
    val app = activity.app
    val chat by app.agent.chat.collectAsState()
    val sessionsDir = remember { File(context.filesDir, "nexus_artifacts").apply { mkdirs() } }
    var source by remember(screen) { mutableStateOf(defaultSource(screen)) }
    var artifactName by remember { mutableStateOf("untitled.html") }
    var preview by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("준비됨") }
    var prompt by remember { mutableStateOf("") }
    var attached by remember { mutableStateOf<List<Pair<String, Uri>>>(emptyList()) }
    var artifacts by remember { mutableStateOf(sessionsDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()) }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "첨부 파일"
            attached = attached + (name to uri)
            if (screen == Screen.CODE) {
                val text = runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
                if (!text.isNullOrBlank() && (name.endsWith(".html", true) || name.endsWith(".js", true) || name.endsWith(".css", true) || name.endsWith(".txt", true))) {
                    source = text
                    artifactName = name
                    status = "$name 불러옴"
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(screen.title, color = NexusColors.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(screenSubtitle(screen), color = NexusColors.Dim, fontSize = 12.sp)
            }
            Text(status, color = NexusColors.Green, fontSize = 11.sp)
        }

        when (screen) {
            Screen.CODE -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { openFile.launch(arrayOf("text/*", "application/javascript", "application/json")) }) { Text("파일 열기") }
                    OutlinedButton(onClick = {
                        val safeName = File(artifactName.ifBlank { "untitled.html" }).name
                            .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        artifactName = safeName
                        val f = File(sessionsDir, safeName)
                        f.writeText(source)
                        artifacts = sessionsDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
                        status = "로컬에 저장됨"
                    }) { Text("저장") }
                    Button(onClick = { preview = true; status = "미리보기 실행" }) { Text("실행") }
                }
                TextField(
                    value = artifactName, onValueChange = { artifactName = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("파일 이름 (.html / .js)") },
                    colors = studioFieldColors()
                )
                Box(Modifier.fillMaxWidth().height(330.dp).background(Color(0xFF080B12), RoundedCornerShape(18.dp)).border(1.dp, NexusColors.Line, RoundedCornerShape(18.dp)).padding(12.dp)) {
                    BasicTextField(
                        value = source, onValueChange = { source = it },
                        modifier = Modifier.fillMaxSize(),
                        textStyle = androidx.compose.ui.text.TextStyle(color = Color(0xFFE1E7F2), fontSize = 13.sp, lineHeight = 19.sp),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(NexusColors.Cyan)
                    )
                }
                if (preview) {
                    Text("실행 결과", color = NexusColors.Text, fontWeight = FontWeight.SemiBold)
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(420.dp).background(Color.White, RoundedCornerShape(16.dp)),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = WebViewClient()
                                loadDataWithBaseURL("https://nexus.local/", previewHtml(source, artifactName), "text/html", "UTF-8", null)
                            }
                        },
                        update = { it.loadDataWithBaseURL("https://nexus.local/", previewHtml(source, artifactName), "text/html", "UTF-8", null) }
                    )
                }
            }
            Screen.ARTIFACTS -> {
                Text("내 기기에 저장된 실행 가능한 결과물", color = NexusColors.Dim, fontSize = 13.sp)
                if (artifacts.isEmpty()) Text("아직 저장된 아티팩트가 없습니다.", color = NexusColors.Dim)
                artifacts.forEach { f ->
                    Row(studioCard(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, color = NexusColors.Text, fontWeight = FontWeight.SemiBold)
                            Text("${f.length()} bytes · ${f.extension.uppercase()}", color = NexusColors.Dim, fontSize = 11.sp)
                        }
                        TextButton(onClick = {
                            artifactName = f.name
                            source = f.readText()
                            preview = true
                            status = "아티팩트 불러옴"
                        }) { Text("실행") }
                        TextButton(onClick = { f.delete(); artifacts = sessionsDir.listFiles()?.filter { it.isFile } ?: emptyList() }) { Text("삭제") }
                    }
                }
                if (preview) {
                    Text("아티팩트 실행 결과 · $artifactName", color = NexusColors.Text, fontWeight = FontWeight.SemiBold)
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(440.dp).background(Color.White, RoundedCornerShape(16.dp)),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = WebViewClient()
                                loadDataWithBaseURL("https://nexus.local/", previewHtml(source, artifactName), "text/html", "UTF-8", null)
                            }
                        },
                        update = { it.loadDataWithBaseURL("https://nexus.local/", previewHtml(source, artifactName), "text/html", "UTF-8", null) }
                    )
                }
            }
            Screen.IMAGE -> {
                Text("이미지 제작 프롬프트", color = NexusColors.Text, fontWeight = FontWeight.SemiBold)
                Text("이미지 생성 엔진 연결 전까지 프롬프트와 참고 파일을 정리하는 작업공간으로 제공됩니다.", color = NexusColors.Dim, fontSize = 12.sp)
                TextField(prompt, { prompt = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 150.dp), label = { Text("만들 이미지 설명") }, colors = studioFieldColors())
                Button(onClick = { status = if (prompt.isBlank()) "프롬프트를 입력하세요" else "프롬프트 작성 완료" }, enabled = prompt.isNotBlank()) { Text("프롬프트 정리") }
            }
            Screen.ASSISTANT, Screen.CHAT -> {
                Text(if (screen == Screen.ASSISTANT) "기기 작업과 일정·정보를 처리하는 NEXUS 비서" else "일반 대화 공간", color = NexusColors.Dim, fontSize = 13.sp)
                Column(
                    Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 440.dp)
                        .background(NexusColors.Panel, RoundedCornerShape(18.dp)).padding(12.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (chat.isEmpty()) Text("대화를 시작해 보세요.", color = NexusColors.Dim, fontSize = 13.sp)
                    chat.takeLast(24).forEach { item ->
                        val mine = item.role == Role.USER
                        Column(
                            Modifier.fillMaxWidth().background(
                                if (mine) NexusColors.Panel3 else NexusColors.Panel2,
                                RoundedCornerShape(14.dp)
                            ).padding(11.dp)
                        ) {
                            Text(if (mine) "나" else if (item.role == Role.SYSTEM) "시스템" else "NEXUS", color = NexusColors.Accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                            Text(item.text, color = NexusColors.Text, fontSize = 13.sp)
                        }
                    }
                }
                TextField(prompt, { prompt = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp), label = { Text("메시지") }, colors = studioFieldColors())
                Button(onClick = {
                    if (prompt.isNotBlank()) {
                        val textAttachments = attached.mapNotNull { (name, uri) ->
                            if (name.endsWith(".txt", true) || name.endsWith(".md", true) || name.endsWith(".json", true) || name.endsWith(".kt", true) || name.endsWith(".js", true) || name.endsWith(".html", true)) {
                                runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(12000) } }.getOrNull()?.let { "첨부 파일 $name 내용:\n$it" }
                            } else null
                        }
                        app.agent.submit((prompt + if (textAttachments.isNotEmpty()) "\n\n" + textAttachments.joinToString("\n\n") else "").take(30000))
                        prompt = ""
                        status = "NEXUS 대화에 전송됨"
                    }
                }, enabled = prompt.isNotBlank()) { Text("전송") }
            }
            Screen.REMOTE -> {
                val connected by NexusAccessibilityService.connected.collectAsState()
                Text("현재 태블릿의 접근성 서비스 기반 조작 작업공간", color = NexusColors.Dim, fontSize = 13.sp)
                Row(studioCard(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("접근성 서비스", color = NexusColors.Text, fontWeight = FontWeight.SemiBold)
                        Text(if (connected) "연결됨" else "연결되지 않음", color = if (connected) NexusColors.Green else NexusColors.Amber, fontSize = 12.sp)
                    }
                    TextButton(onClick = { activity.startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) { Text("설정 열기") }
                }
                Text("조작할 내용을 자연어로 입력하면 NEXUS 에이전트가 기존 권한·확인 절차에 따라 실행합니다.", color = NexusColors.Dim, fontSize = 12.sp)
                TextField(prompt, { prompt = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp), label = { Text("이 기기에서 수행할 작업") }, colors = studioFieldColors())
                Button(onClick = {
                    if (prompt.isNotBlank()) {
                        app.agent.submit("현재 기기에서 다음 작업을 수행해 줘: $prompt")
                        prompt = ""
                        status = "작업 요청 전송됨"
                    }
                }, enabled = prompt.isNotBlank()) { Text("작업 요청") }
                Text("원격 네트워크를 통한 다른 기기 제어는 별도 페어링·인증 서버가 필요하며, 이 화면은 현재 기기 제어용입니다.", color = NexusColors.Amber, fontSize = 12.sp)
            }
            else -> Unit
        }

        Row(studioCard(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("첨부 파일", color = NexusColors.Text, fontWeight = FontWeight.SemiBold)
                Text(if (attached.isEmpty()) "문서·코드·이미지를 추가할 수 있습니다." else "${attached.size}개 첨부됨", color = NexusColors.Dim, fontSize = 11.sp)
            }
            OutlinedButton(onClick = { openFile.launch(arrayOf("*/*")) }) { Text("파일 첨부") }
        }
        attached.forEach { (name, _) ->
            Text("• $name", color = NexusColors.Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun defaultSource(screen: Screen): String = when (screen) {
    Screen.CODE -> """<!doctype html>
<html lang="ko">
<head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>NEXUS Artifact</title>
<style>body{font-family:system-ui;background:#10131c;color:#f5f5f7;padding:24px}button{padding:10px 16px;border:0;border-radius:12px;background:#8c9eff}</style></head>
<body><h1>Hello, NEXUS</h1><p>HTML과 JavaScript 결과물을 이곳에서 실행할 수 있습니다.</p><button onclick="document.querySelector('p').textContent='JavaScript 실행 성공!'">테스트</button></body></html>""".trimIndent()
    else -> ""
}

private fun previewHtml(src: String, name: String): String {
    return if (name.endsWith(".html", true) || src.trimStart().startsWith("<!doctype", true) || src.trimStart().startsWith("<html", true)) src
    else """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head><body style="font-family:monospace;padding:16px"><pre id="out"></pre><script>
try { ${src} ; document.getElementById('out').textContent += '\n\n[JavaScript 실행 완료]'; }
catch(e) { document.getElementById('out').textContent = e.stack || String(e); }
</script></body></html>"""
}

@Composable
private fun studioFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = NexusColors.Text, unfocusedTextColor = NexusColors.Text,
    focusedBorderColor = NexusColors.Accent, unfocusedBorderColor = NexusColors.Line,
    focusedLabelColor = NexusColors.Accent, unfocusedLabelColor = NexusColors.Dim,
    cursorColor = NexusColors.Cyan
)

private fun screenSubtitle(screen: Screen) = when (screen) {
    Screen.CODE -> "HTML · CSS · JavaScript 편집 및 미리보기"
    Screen.IMAGE -> "이미지 생성 프롬프트와 참고 자료"
    Screen.ASSISTANT -> "NEXUS 에이전트 작업 인터페이스"
    Screen.CHAT -> "일반적인 질문과 대화"
    Screen.ARTIFACTS -> "저장한 코드와 실행 결과물"
    Screen.REMOTE -> "기기 화면·앱 조작 및 작업 요청"
    else -> "NEXUS 작업공간"
}
