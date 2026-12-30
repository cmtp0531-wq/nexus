package com.nexus.agent.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.view.ViewGroup
import android.webkit.WebSettings
import android.os.Looper
import android.view.MotionEvent
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.nexus.agent.agent.ArtifactShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 1.0.34 — 클로드(Claude) 앱 스타일 아티팩트 뷰어.
 *
 * 채팅의 아티팩트 카드·아티팩트 보관함·자동화 협업실에서 [ArtifactSheet.open] 을 부르면
 * 화면 이동 없이 이 전체화면 뷰어가 현재 화면 위에 바로 덮인다.
 * 상단 바: 제목 + 파일 종류 배지 · `미리보기 | 코드` 세그먼트 · 복사 · 보관함 저장 · 새로고침 · 닫기(✕)
 */
enum class ViewerTab { PREVIEW, CODE }

data class ArtifactRequest(
    val name: String,
    val source: String,
    val startTab: ViewerTab = ViewerTab.PREVIEW,
    /** 1.0.97 — 이 아티팩트가 있던 대화방 id. [AI로 수정]·오류 배너 수정 요청이 다른 방으로 새지 않게 그 방으로 보낸다 */
    val sessionId: Long? = null,
)

/** 전역 한 장짜리 요청 — 어느 화면에서든 [open] 하면 NexusRoot 가 오버레이를 띄운다. */
object ArtifactSheet {
    var request by mutableStateOf<ArtifactRequest?>(null)
    /** 1.0.36 — 뷰어의 [AI로 수정] 으로 코딩 모드가 시작되면 홈 채팅으로 보내기 위한 신호 */
    var goHomeSignal by mutableIntStateOf(0)

    fun open(name: String, source: String, startTab: ViewerTab = ViewerTab.PREVIEW, sessionId: Long? = null) {
        request = ArtifactRequest(name, source, startTab, sessionId)
    }

    fun close() { request = null }

    fun requestGoHome() { goHomeSignal = goHomeSignal + 1 }
}

/** 1.0.34/1.0.36 — 클로드 스타일 아티팩트 뷰어 오버레이 (전체화면 · 슬라이드/페이드 모션 · 다운로드/공유/AI 수정) */
@Composable
fun ArtifactViewerOverlay(request: ArtifactRequest, onClose: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as? com.nexus.agent.NexusApp
    val scope = rememberCoroutineScope()
    val ext = remember(request.name, request.source) { codeExtension(request.name.substringAfterLast('.', ""), request.source) }
    val canPreview = remember(ext) { isPreviewableExt(ext) }
    var tab by remember(request.name, request.source) {
        mutableStateOf(if (request.startTab == ViewerTab.PREVIEW && canPreview) ViewerTab.PREVIEW else ViewerTab.CODE)
    }
    var refreshKey by remember { mutableIntStateOf(0) }
    var saved by remember(request.name, request.source) { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var downloaded by remember { mutableStateOf(false) }
    var shared by remember { mutableStateOf(false) }
    var busyShare by remember { mutableStateOf(false) }
    var editInput by remember(request.name, request.source) { mutableStateOf("") }
    val lines = remember(request.source) { request.source.count { it == '\n' } + 1 }
    val githubToken = remember(app) { runCatching { app?.secure?.get("key_github") }.getOrNull().orEmpty().trim() }

    // 1.0.36 — 뷰어가 열리고 닫힐 때 부드러운 슬라이드 + 페이드 모션
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(request.name, request.source) { shown = true }
    val dismiss: () -> Unit = {
        if (shown) {
            shown = false
            scope.launch { delay(160); onClose() }
        } else onClose()
    }
    BackHandler(onBack = dismiss)

    // 1.0.36 — 뷰어를 열면 현재 아티팩트를 기억해 두어, 코딩 모드에서 "배경색 바꿔줘" 같은 후속 수정이 이 코드를 이어받는다
    LaunchedEffect(request.name, request.source) {
        runCatching { app?.agent?.rememberArtifact(request.name, request.source) }
    }

    AnimatedVisibility(
        visible = shown,
        enter = slideInVertically(NexusMotion.easeOut(340)) { it / 10 } + fadeIn(tween(220)),
        exit = slideOutVertically(tween(170)) { it / 14 } + fadeOut(tween(150)),
    ) {
        Box(Modifier.fillMaxSize().background(NexusColors.Bg)) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                // ── 상단 바 ──
                Row(
                    Modifier.fillMaxWidth().padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(NexusColors.Cyan.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(if (canPreview) Glyph.ARTIFACT else Glyph.CODE, NexusColors.Cyan, size = 17.dp) }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            request.name, color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Badge(artifactKind(request.name.substringAfterLast('.', ""), request.source), NexusColors.Mist)
                            Text("${lines}줄", color = NexusColors.Faint, fontSize = 11.sp)
                            if (saved) Badge("보관함 저장됨", NexusColors.Green)
                            if (copied) Badge("복사됨", NexusColors.Green)
                            if (downloaded) Badge("Download/NOX/ 저장됨", NexusColors.Green)
                            if (shared) Badge("공유됨", NexusColors.Green)
                        }
                    }
                    // 미리보기 | 코드 세그먼트
                    Row(
                        Modifier.clip(RoundedCornerShape(50)).background(NexusColors.Panel2)
                            .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(50)).padding(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SegmentTab("미리보기", selected = tab == ViewerTab.PREVIEW, enabled = canPreview) { tab = ViewerTab.PREVIEW }
                        SegmentTab("코드", selected = tab == ViewerTab.CODE, enabled = true) { tab = ViewerTab.CODE }
                    }
                }
                // ── 도구 줄: 복사 · 보관함 저장 · 다운로드 · 공유(웹 링크/파일) · GitHub 올리기 · 새로고침 ──
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ViewerChip(Glyph.COPY, "복사") {
                        runCatching {
                            val cm = context.getSystemService(ClipboardManager::class.java)
                            cm?.setPrimaryClip(ClipData.newPlainText(request.name, request.source))
                        }
                        copied = true
                        Toast.makeText(context, "코드를 복사했어요", Toast.LENGTH_SHORT).show()
                    }
                    ViewerChip(Glyph.LIBRARY, "보관함 저장") {
                        saveArtifactAuto(context, request.name, request.source)
                        saved = true
                        Toast.makeText(context, "보관함에 저장했어요", Toast.LENGTH_SHORT).show()
                    }
                    ViewerChip(Glyph.DOWNLOAD, if (downloaded) "저장됨" else "다운로드") {
                        val msg = ArtifactShare.saveToDownloads(context, request.name, request.source)
                        if (msg.startsWith("Download")) downloaded = true
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                    ViewerChip(Glyph.SHARE, if (busyShare) "공유 중…" else "공유") {
                        if (!busyShare) {
                            busyShare = true
                            val fileName = ArtifactShare.downloadFileName(request.name, request.source)
                            val token = githubToken
                            scope.launch {
                                var done = false
                                if (token.isNotBlank() && app != null) {
                                    val gist = withContext(Dispatchers.IO) { ArtifactShare.createGist(token, fileName, request.source, app.http) }
                                    if (gist != null) {
                                        val preview = ArtifactShare.previewUrlFrom(gist, fileName)
                                        ArtifactShare.shareText(context, ArtifactShare.shareMessage(preview, gist), preview)
                                        shared = true
                                        done = true
                                    }
                                }
                                if (!done) {
                                    withContext(Dispatchers.IO) { ArtifactShare.shareAsFile(context, request.name, request.source) }
                                    if (token.isBlank()) Toast.makeText(context, ArtifactShare.NO_GITHUB_NOTICE, Toast.LENGTH_LONG).show()
                                }
                                busyShare = false
                            }
                        }
                    }
                    if (githubToken.isNotBlank()) {
                        ViewerChip(Glyph.GITHUB, if (busyShare) "올리는 중…" else "GitHub 올리기") {
                            if (!busyShare && app != null) {
                                busyShare = true
                                val fileName = ArtifactShare.downloadFileName(request.name, request.source)
                                scope.launch {
                                    val gist = withContext(Dispatchers.IO) { ArtifactShare.createGist(githubToken, fileName, request.source, app.http) }
                                    if (gist != null) {
                                        val preview = ArtifactShare.previewUrlFrom(gist, fileName)
                                        runCatching {
                                            val cm = context.getSystemService(ClipboardManager::class.java)
                                            cm?.setPrimaryClip(ClipData.newPlainText("NOX 아티팩트 링크", preview))
                                        }
                                        shared = true
                                        Toast.makeText(context, "GitHub에 올렸어요 · $preview", Toast.LENGTH_LONG).show()
                                    } else {
                                        Toast.makeText(context, "GitHub 업로드에 실패했어요", Toast.LENGTH_SHORT).show()
                                    }
                                    busyShare = false
                                }
                            }
                        }
                    }
                    if (tab == ViewerTab.PREVIEW && canPreview) {
                        ViewerChip(Glyph.REFRESH, "새로고침") { refreshKey++ }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(0.6.dp).background(NexusColors.Hairline))
                // ── 본문 ──
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when {
                        tab == ViewerTab.PREVIEW && canPreview -> {
                            WebPreview(
                                html = previewHtml(request.source, request.name),
                                modifier = Modifier.fillMaxSize(),
                                refreshKey = refreshKey,
                                // 1.0.47 — 빨간 오류 배너를 탭하면 뷰어가 닫히고 그 아티팩트가 있던 채팅방 AI 에게 오류 수정을 바로 맡긴다
                                // 1.0.97 — request.sessionId 를 그대로 넘겨 다른 채팅방으로 보내지 않는다
                                onFixError = { msg ->
                                    val a = app
                                    if (a != null && a.agent.submitArtifactError(request.name, request.source, msg, request.sessionId)) {
                                        Toast.makeText(context, "AI가 오류를 수정하기 시작했어요", Toast.LENGTH_SHORT).show()
                                        onClose()
                                        ArtifactSheet.requestGoHome()
                                    } else {
                                        val why = a?.agent?.lastArtifactFixNotice.orEmpty().ifBlank { "지금은 다른 작업 중이에요" }
                                        Toast.makeText(context, why, Toast.LENGTH_LONG).show()
                                    }
                                },
                            )
                        }
                        else -> CodeTab(request.source)
                    }
                }
                // ── 1.0.36 — AI로 수정 입력 바: 현재 아티팩트 전체 코드를 컨텍스트로 코딩 모드(runCoding)를 즉시 실행 ──
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp)
                        .clip(RoundedCornerShape(24.dp)).background(NexusColors.Panel)
                        .border(0.8.dp, NexusColors.Hairline, RoundedCornerShape(24.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.SPARKLE, NexusColors.Mist, size = 14.dp)
                    Spacer(Modifier.width(8.dp))
                    BasicTextField(
                        value = editInput,
                        onValueChange = { editInput = it },
                        modifier = Modifier.weight(1f).padding(vertical = 7.dp),
                        textStyle = TextStyle(color = NexusColors.Text, fontSize = 13.5.sp, lineHeight = 19.sp),
                        cursorBrush = SolidColor(NexusColors.Mist),
                        maxLines = 3,
                        decorationBox = { inner ->
                            Box {
                                if (editInput.isEmpty()) {
                                    Text(
                                        "이 아티팩트 수정 지시…",
                                        color = NexusColors.Faint, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    Spacer(Modifier.width(4.dp))
                    val canSend = editInput.isNotBlank()
                    Box(
                        Modifier.size(32.dp).clip(CircleShape)
                            .background(if (canSend) NexusColors.Mist else NexusColors.Panel3)
                            .bouncyClick(enabled = canSend) {
                                val ins = editInput.trim()
                                val a = app
                                if (ins.isNotEmpty() && a != null) {
                                    val ok = a.agent.submitArtifactEdit(request.name, request.source, ins, request.sessionId)
                                    if (ok) {
                                        editInput = ""
                                        Toast.makeText(context, "AI가 아티팩트를 수정하기 시작했어요", Toast.LENGTH_SHORT).show()
                                        onClose()
                                        ArtifactSheet.requestGoHome()
                                    } else {
                                        val why = a.agent.lastArtifactFixNotice.ifBlank { "지금은 다른 작업 중이에요" }
                                        Toast.makeText(context, why, Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.SEND, if (canSend) NexusColors.OnMist else NexusColors.Faint, size = 14.dp) }
                }
            }
        }
    }
}

@Composable
private fun SegmentTab(text: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) NexusColors.Mist else Color.Transparent)
            .bouncyClick(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = when {
                selected -> NexusColors.OnMist
                enabled -> NexusColors.Text.copy(alpha = 0.88f)
                else -> NexusColors.Faint
            },
            fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1,
        )
    }
}

@Composable
private fun ViewerChip(glyph: Glyph, label: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(RoundedCornerShape(9.dp)).background(NexusColors.Panel2)
            .border(0.6.dp, NexusColors.Hairline, RoundedCornerShape(9.dp))
            .bouncyClick(onClick = onClick).padding(horizontal = 9.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlyphIcon(glyph, NexusColors.Mist, size = 12.dp)
        Spacer(Modifier.width(5.dp))
        Text(label, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 11.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** 줄 번호 + 모노스페이스 코드 뷰 (가로 스크롤 · 선택 복사) */
@Composable
private fun CodeTab(source: String) {
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val lineNumbers = remember(source) {
        val count = source.count { it == '\n' } + 1
        (1..count).joinToString("\n")
    }
    Box(Modifier.fillMaxSize().background(NexusColors.CodeBg).verticalScroll(vScroll).horizontalScroll(hScroll).padding(12.dp)) {
        Row {
            SelectionContainer {
                Text(
                    lineNumbers, color = NexusColors.Faint, fontSize = 12.5.sp, lineHeight = 20.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
            Spacer(Modifier.width(12.dp))
            SelectionContainer {
                Text(
                    source.ifEmpty { " " }, color = NexusColors.Text, fontSize = 12.5.sp, lineHeight = 20.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}

/**
 * 1.0.34 — WebView 미리보기 (개선판).
 *  - 스크롤 컨테이너 안에서도 터치·드래그가 먹도록 `requestDisallowInterceptTouchEvent(true)` 적용
 *  - `WebChromeClient.onConsoleMessage` + window.onerror 브리지로 JS 런타임 오류를 하단 배너로 표시
 *  - [refreshKey] 가 바뀌면 같은 HTML 이라도 새로 불러온다
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebPreview(html: String, modifier: Modifier = Modifier, refreshKey: Int = 0, onFixError: ((String) -> Unit)? = null) {
    var jsError by remember { mutableStateOf("") }
    val main = remember { Handler(Looper.getMainLooper()) }
    fun reportError(msg: String) {
        val clean = msg.trim().take(260)
        if (clean.isNotEmpty()) main.post { jsError = clean }
    }
    Box(modifier) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    // 1.0.36 — 일부 기기에서 WebView 가 0px 로 접혀 백지가 되는 문제 방지: 레이아웃 파라미터를 명시한다
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setBackgroundColor(android.graphics.Color.parseColor("#0B0E17"))
                    settings.javaScriptEnabled = true
                    // 1.0.36 — https/http 혼합 콘텐츠(CDN · 이미지 · 스크립트)를 막지 않는다
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    settings.domStorageEnabled = true
                    settings.databaseEnabled = true
                    settings.useWideViewPort = true
                    settings.loadWithOverviewMode = true
                    settings.builtInZoomControls = true
                    settings.displayZoomControls = false
                    settings.setSupportZoom(true)
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.allowFileAccess = true
                    // 1.0.47 — WebGL·하드웨어 가속·저장소를 확실히 켠다 (Three.js/3D 아티팩트가 검게 나오지 않게)
                    settings.setSupportMultipleWindows(false)
                    settings.allowContentAccess = true
                    setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
                    addJavascriptInterface(JsErrorBridge { reportError(it) }, "NoxBridge")
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            view?.evaluateJavascript(
                                "(function(){if(window.__noxErrHooked)return;window.__noxErrHooked=true;" +
                                    "window.addEventListener('error',function(e){try{if(window.NoxBridge)NoxBridge.report('JS 오류: '+(e.message||e.error)+' (line '+(e.lineno||'?')+')');}catch(_){}});" +
                                    "window.addEventListener('unhandledrejection',function(e){try{if(window.NoxBridge)NoxBridge.report('Promise 오류: '+String((e.reason&&e.reason.message)||e.reason||''));}catch(_){}});" +
                                    "})();",
                                null,
                            )
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            val msg = consoleMessage?.message().orEmpty()
                            val level = consoleMessage?.messageLevel()
                            if (level == ConsoleMessage.MessageLevel.ERROR || msg.contains("Uncaught", ignoreCase = true)) {
                                reportError(msg)
                            }
                            return super.onConsoleMessage(consoleMessage)
                        }
                    }
                    // 1.0.34 — 부모 스크롤 컨테이너가 터치를 가로채지 못하게 (웹앱·게임·캔버스 조작 수리)
                    setOnTouchListener { v, ev ->
                        when (ev.actionMasked) {
                            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> v.parent?.requestDisallowInterceptTouchEvent(true)
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        false
                    }
                }
            },
            update = { view ->
                val key = "$refreshKey::$html"
                if (view.tag != key) {
                    view.tag = key
                    view.loadDataWithBaseURL("https://nexus.local/", html, "text/html", "UTF-8", null)
                }
            },
        )
        AnimatedVisibility(
            visible = jsError.isNotBlank(),
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(8.dp).clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF3A1F24)).border(0.6.dp, NexusColors.Red.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .then(
                        if (onFixError != null) Modifier.clickable {
                            val msg = jsError
                            jsError = ""
                            onFixError(msg)
                        } else Modifier
                    )
                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        jsError, color = Color(0xFFFFD7D7), fontSize = 11.5.sp, lineHeight = 16.sp,
                        fontFamily = FontFamily.Monospace, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    )
                    if (onFixError != null) {
                        Text(
                            "⚡ 탭해서 AI에게 오류 수정 시키기", color = Color(0xFFFFE08A), fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                Box(
                    Modifier.size(28.dp).clip(CircleShape).clickable { jsError = "" },
                    contentAlignment = Alignment.Center,
                ) { GlyphIcon(Glyph.CLOSE, Color(0xFFFFD7D7), size = 12.dp) }
            }
        }
    }
}

/** JS 다리 — window.onerror / unhandledrejection 을 Kotlin 으로 전달 */
private class JsErrorBridge(private val onError: (String) -> Unit) {
    @JavascriptInterface
    fun report(message: String?) {
        if (!message.isNullOrBlank()) onError(message)
    }
}

// ─────────────────────────── 1.0.34 — previewHtml (HTML/SVG/CSS/JS + React/JSX/TSX) ───────────────────────────

const val REACT_CDN = "https://unpkg.com/react@18/umd/react.production.min.js"
const val REACT_DOM_CDN = "https://unpkg.com/react-dom@18/umd/react-dom.production.min.js"
const val BABEL_CDN = "https://unpkg.com/@babel/standalone@7/babel.min.js"
const val REACT_CDN_FALLBACK = "https://cdn.jsdelivr.net/npm/react@18/umd/react.production.min.js"
const val REACT_DOM_CDN_FALLBACK = "https://cdn.jsdelivr.net/npm/react-dom@18/umd/react-dom.production.min.js"
const val BABEL_CDN_FALLBACK = "https://cdn.jsdelivr.net/npm/@babel/standalone@7/babel.min.js"

/** 1.0.36 — Tailwind Play CDN 주소 */
const val TAILWIND_CDN = "https://cdn.tailwindcss.com"

/** 1.0.47 — Three.js importmap CDN 주소 (unpkg + jsdelivr 이중 폴백) */
const val THREE_CDN_JSDELIVR = "https://cdn.jsdelivr.net/npm/three@0.170.0/build/three.module.js"
const val THREE_ADDONS_CDN_JSDELIVR = "https://cdn.jsdelivr.net/npm/three@0.170.0/examples/jsm/"
const val THREE_CDN_UNPKG = "https://unpkg.com/three@0.170.0/build/three.module.js"
const val THREE_IMPORTMAP = """<script type="importmap">{"imports":{"three":"$THREE_CDN_JSDELIVR","three/addons/":"$THREE_ADDONS_CDN_JSDELIVR"}}</script>"""
const val THREE_IMPORTMAP_FALLBACK = """<script type="importmap">{"imports":{"three":"$THREE_CDN_UNPKG","three/addons/":"https://unpkg.com/three@0.170.0/examples/jsm/"}}</script>"""

/** HTML 에 Three.js 모듈 import 가 있는데 importmap 이 없으면 jsdelivr importmap 을 넣는다 (순수 로직) */
fun withThreeImportMap(html: String): String {
    val lower = html.lowercase()
    val usesThree = Regex("""from\s+['"]three(?:/[^'"]*)?['"]|"three"\s*:""").containsMatchIn(html) || lower.contains("three.module.js")
    if (!usesThree || lower.contains("importmap")) return html
    val idx = html.indexOf("<script", ignoreCase = true)
    return if (idx >= 0) html.substring(0, idx) + THREE_IMPORTMAP + "\n" + html.substring(idx) else THREE_IMPORTMAP + "\n" + html
}

/** 1.0.47 — 페이지 로드 전부터 JS 오류를 잡아 NoxBridge 로 보내는 훅을 <head> 맨 앞에 넣는다 (순수 로직) */
const val ERROR_HOOK_SCRIPT = "<script>(function(){window.__noxErrHooked=true;function r(m){try{if(window.NoxBridge&&m)NoxBridge.report(String(m).slice(0,260));}catch(e){}}" +
    "window.addEventListener('error',function(e){r('JS 오류: '+(e.message||e.error)+(e.lineno?' (line '+e.lineno+')':''));});" +
    "window.addEventListener('unhandledrejection',function(e){r('Promise 오류: '+((e.reason&&e.reason.message)||e.reason||''));});" +
    "var _ce=console.error;console.error=function(){try{r(Array.prototype.join.call(arguments,' '));}catch(e){}return _ce.apply(console,arguments);};})();</script>"

fun withErrorHook(html: String): String {
    if (html.contains("window.NoxBridge")) return html
    val lower = html.lowercase()
    val head = lower.indexOf("<head")
    if (head >= 0) {
        val close = html.indexOf('>', head)
        if (close >= 0) return html.substring(0, close + 1) + ERROR_HOOK_SCRIPT + html.substring(close + 1)
    }
    return ERROR_HOOK_SCRIPT + html
}

private val tailwindClassPattern = Regex(
    """(?:^|\s)(?:flex|grid|hidden|inline-flex|inline-block|items-(?:center|start|end|stretch)|justify-(?:center|between|around|start|end)|gap-\d+|p[xytblr]?-\d+|m[xytblr]?-\d+|px-\d+|py-\d+|w-(?:\d+|full|screen|fit)|h-(?:\d+|full|screen|fit)|min-h-(?:screen|full)|max-w-[a-z0-9]+|text-(?:xs|sm|base|lg|xl|\d?xl|left|center|right|[a-z]+-\d{2,3})|font-(?:bold|semibold|medium|normal)|bg-[a-z]+-\d{2,3}|rounded(?:-[a-z]+|-\d+)?|shadow(?:-[a-z]+)?|border(?:-[a-z0-9]+)?|space-[xy]-\d+|animate-[a-z-]+|hover:[a-z-]+)"""
)

/** HTML/JSX 코드에 Tailwind 유틸리티 클래스가 쓰였는지 감지한다 (순수 로직) */
fun usesTailwindClasses(src: String): Boolean {
    if (!src.contains("class", ignoreCase = true)) return false
    val classAttr = Regex("class(?:Name)?\\s*=\\s*[\"']([^\"']+)[\"']")
    val classes = classAttr.findAll(src).map { it.groupValues[1] }.toList()
    val tokens = classes.flatMap { it.split(Regex("\\s+")) }.map { it.trim().trimEnd(':') }.filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return false
    val hits = tokens.count { tailwindClassPattern.matches(it) || Regex("(?:sm|md|lg|xl|2xl):[a-z0-9-]+").matches(it) }
    val prefixCount = tokens.count { tok ->
        tok.contains('-') && (tok.startsWith("p-") || tok.startsWith("m-") || tok.startsWith("text-") ||
            tok.startsWith("bg-") || tok.startsWith("rounded") || tok.startsWith("gap-") ||
            tok.startsWith("w-") || tok.startsWith("h-") || tok.startsWith("flex") || tok.startsWith("grid"))
    }
    return hits >= 2 || prefixCount >= 2
}

/** <!doctype>/<html> 없는 부분 HTML 조각인지 (순수 로직) */
fun looksLikeHtmlFragment(src: String): Boolean {
    val t = src.trimStart()
    if (t.isEmpty() || !t.startsWith("<")) return false
    val lower = t.lowercase()
    if (lower.startsWith("<!doctype") || lower.startsWith("<html")) return false
    return Regex("""(?i)<(div|section|main|header|footer|nav|article|aside|button|span|p|h[1-6]|ul|ol|li|table|form|input|canvas|style|script|svg)\b""").containsMatchIn(t)
}

/** 1.0.36 — 부분 HTML 조각을 viewport·기본 다크 스타일이 들어간 완전한 HTML5 문서로 감싼다 */
fun wrapHtmlFragment(src: String): String {
    val tail = if (usesTailwindClasses(src)) "\n<script src=\"$TAILWIND_CDN\"></script>" else ""
    return """<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">$tail
<style>html,body{margin:0;min-height:100%;background:#0b0e17;color:#eef2fa;font-family:system-ui,-apple-system,'Noto Sans KR',sans-serif}</style>
</head><body>
$src
</body></html>"""
}

/** 1.0.36 — 완전한 HTML 문서에 Tailwind 클래스가 감지되면 Tailwind Play CDN 보조 스크립트를 넣는다 */
fun withTailwindCdn(html: String): String {
    if (!usesTailwindClasses(html)) return html
    if (html.contains(TAILWIND_CDN)) return html
    val tag = "<script src=\"$TAILWIND_CDN\"></script>"
    val headIdx = html.indexOf("</head>", ignoreCase = true)
    if (headIdx >= 0) return html.substring(0, headIdx) + tag + "\n" + html.substring(headIdx)
    val bodyIdx = html.indexOf("<body", ignoreCase = true)
    if (bodyIdx >= 0) return html.substring(0, bodyIdx) + tag + "\n" + html.substring(bodyIdx)
    return tag + "\n" + html
}

/**
 * 미리보기용 HTML 문서를 만든다 (순수 Kotlin, 단위 테스트 대상).
 *  - HTML: 원문 그대로
 *  - SVG · CSS: 감싸서 렌더링
 *  - React/JSX/TSX (확장자 jsx/tsx 또는 코드에 React·export default·JSX 문법): React 18 UMD + Babel Standalone 으로 변환·마운트
 *  - 그 외 JS: `<pre id="out">` + try/catch 실행
 */
fun previewHtml(src: String, name: String): String {
    val lower = src.trimStart().lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    val htmlExt = ext == "html" || ext == "htm" || ext == "xhtml"
    return when {
        // 1.0.36 — 확장자가 html 인데 <!doctype>/<html> 없이 <div>…</div><script>…</script> 조각만 오면 완전한 HTML5 문서로 감싼다
        htmlExt && !lower.startsWith("<!doctype", true) && !lower.startsWith("<html", true) && looksLikeHtmlFragment(src) -> wrapHtmlFragment(src)
        htmlExt || lower.startsWith("<!doctype", true) || lower.startsWith("<html", true) -> withErrorHook(withThreeImportMap(withTailwindCdn(src)))
        ext == "svg" || lower.startsWith("<svg", true) ->
            """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><style>html,body{margin:0;height:100%;display:grid;place-items:center;background:#0b0e17}svg{max-width:96vw;max-height:92vh}</style></head><body>$src</body></html>"""
        ext == "css" ->
            """<!doctype html><html><head><meta charset="utf-8"><style>$src</style></head><body style="font-family:system-ui;background:#10131c;color:#f5f5f7;padding:24px"><h1>CSS 미리보기</h1><p>스타일시트가 적용되었습니다.</p><button>버튼</button></body></html>"""
        isReactArtifact(name, src) -> reactPreviewHtml(src, name)
        else -> """<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head><body style="font-family:monospace;padding:16px;background:#0b0e17;color:#f5f5f7"><pre id="out" style="white-space:pre-wrap"></pre><script>
try { ${src} ; document.getElementById('out').textContent += '\n\n[JavaScript 실행 완료]'; }
catch(e) { document.getElementById('out').textContent = e.stack || String(e); }
</script></body></html>"""
    }
}

/**
 * JSX/TSX 모듈 문법을 그대로 실행할 수 있는 스크립트 형태로 바꾼다 (순수 로직).
 * - `import ... from 'react'` → `const { 훅들 } = React;` (import 줄 제거)
 * - `export default function App` → `function App` + 끝에 `const __NoxDefault = App;`
 * - `export default (...) => ...` → `const __NoxDefault = ...`
 * - `export const/function` → `export` 키워드만 제거
 */
fun normalizeJsxSource(src: String): String {
    val out = StringBuilder()
    val defaults = mutableListOf<String>()
    val lines = src.replace("\r\n", "\n").split("\n")
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        if (trimmed.startsWith("import ") || trimmed.startsWith("import{")) {
            // side-effect import (import './style.css';) 는 그 줄만 건너뛴다
            if (Regex("""^import\s*['"][^'"]+['"];?\s*""").matches(trimmed)) { i++; continue }
            // 여러 줄 import 를 한 덩어리로 모은다
            val buf = StringBuilder(trimmed)
            var j = i
            while (!Regex("""from\s+['"][^'"]+['"]""").containsMatchIn(buf.toString()) && j + 1 < lines.size && j - i < 6) {
                j++
                buf.append(' ').append(lines[j].trim())
            }
            val m = Regex("""^import\s+(.*?)\s+from\s+['"]([^'"]+)['"]""").find(buf.toString())
            if (m == null) {
                // from 이 없는 주석 같은 줄은 그 줄만 버린다 (다음 코드를 삼키지 않게)
                i++
                continue
            }
            val what = m.groupValues[1].trim()
            val module = m.groupValues[2]
            if (module == "react" || module.startsWith("react/")) {
                val named = Regex("""\{([^}]*)\}""").find(what)?.groupValues?.get(1).orEmpty()
                val names = named.split(",").map { it.trim().substringBefore(" as ").trim() }.filter { it.isNotEmpty() && it != "React" }
                if (names.isNotEmpty()) out.append("const { ${names.joinToString(", ")} } = React;\n")
            } else if (module == "react-dom" || module == "react-dom/client") {
                // ReactDOM 은 전역으로 이미 존재한다
                out.append("// (react-dom is global)\n")
            }
            i = j + 1
            continue
        }
        var l = line
        // export default function/class Name
        Regex("""^(\s*)export\s+default\s+(async\s+)?function\s+([A-Za-z_$][\w$]*)""").find(l)?.let { m ->
            val name = m.groupValues[3]
            defaults += name
            l = l.replace(m.value, "${m.groupValues[1]}${m.groupValues[2]}function $name")
        }
        Regex("""^(\s*)export\s+default\s+class\s+([A-Za-z_$][\w$]*)""").find(l)?.let { m ->
            val name = m.groupValues[2]
            defaults += name
            l = l.replace(m.value, "${m.groupValues[1]}class $name")
        }
        // export default <표현식/화살표 함수>
        l = Regex("""^(\s*)export\s+default\s+""").replace(l) { m -> "${m.groupValues[1]}const __NoxDefault = " }
        // export const/let/var/function/class/async
        l = Regex("""^(\s*)export\s+(?=(?:const|let|var|function|class|async)\b)""").replace(l) { m -> m.groupValues[1] }
        out.append(l).append('\n')
        i++
    }
    if (defaults.isNotEmpty()) {
        out.append(defaults.joinToString("\n") { "const __NoxDefault = $it;" }).append('\n')
    }
    return out.toString().trimEnd()
}

private fun escapeForScriptTag(src: String): String =
    src.replace(Regex("(?i)</script"), "<\\/script").replace("<!--", "<\\!--")

private fun reactPreviewHtml(src: String, name: String): String {
    val tsx = name.trim().lowercase().endsWith(".tsx") || name.contains("tsx", true)
    val normalized = normalizeJsxSource(src)
    val safe = escapeForScriptTag(normalized)
    val filename = if (tsx) "component.tsx" else "component.jsx"
    val presets = "[['react'], ['typescript', { isTSX: true, allExtensions: true }]]"
    val tw = if (usesTailwindClasses(src)) "\n<script src=\"$TAILWIND_CDN\"></script>" else ""
    return """<!doctype html><html lang="ko"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">$tw
<style>
html,body{margin:0;min-height:100%;background:#0b0e17;color:#eef2fa;font-family:system-ui,-apple-system,'Noto Sans KR',sans-serif}
#root{min-height:100vh}
#nox-banner{position:fixed;left:10px;right:10px;bottom:10px;padding:10px 12px;border-radius:12px;background:#3a1f24;color:#ffd7d7;font:12px/1.5 monospace;white-space:pre-wrap;z-index:9999;display:none}
.nox-offline{padding:24px;font:14px/1.6 system-ui;color:#a0a0a8}
</style></head><body>
<div id="root"></div>
<div id="nox-banner"></div>
<script type="text/plain" id="nox-source">$safe</script>
<script>
(function(){
  function banner(msg){ var b=document.getElementById('nox-banner'); b.style.display='block'; b.textContent=msg; }
  function loadOne(urls, idx, done){
    if (idx >= urls.length) { done(false); return; }
    var s = document.createElement('script');
    s.src = urls[idx];
    s.onload = function(){ done(true); };
    s.onerror = function(){ s.remove(); loadOne(urls, idx + 1, done); };
    document.head.appendChild(s);
  }
  function showOffline(){
    banner('React 미리보기를 실행하려면 인터넷으로 React 18 CDN(unpkg / jsdelivr)을 한 번 불러와야 해요. 오프라인이라면 코드 탭에서 코드를 복사해 쓰세요.');
    var r = document.getElementById('root');
    if (r) r.innerHTML = '<div class="nox-offline">React 라이브러리를 불러오지 못했어요. 새로고침을 눌러 다시 시도하거나 코드 탭에서 복사하세요.</div>';
  }
  loadOne(['$REACT_CDN', '$REACT_CDN_FALLBACK'], 0, function(ok1){
    if (!ok1) { showOffline(); return; }
    loadOne(['$REACT_DOM_CDN', '$REACT_DOM_CDN_FALLBACK'], 0, function(ok2){
      if (!ok2) { showOffline(); return; }
      loadOne(['$BABEL_CDN', '$BABEL_CDN_FALLBACK'], 0, function(ok3){
        if (!ok3) { showOffline(); return; }
        runApp();
      });
    });
  });
  function runApp(){
    try {
      var src = document.getElementById('nox-source').textContent;
      var out = Babel.transform(src, { presets: $presets, filename: '$filename' }).code;
      out += '\n;(function(){ var C = (typeof __NoxDefault !== "undefined") ? __NoxDefault : (typeof App !== "undefined") ? App : null; if (!C) { throw new Error("내보낼 React 컴포넌트를 찾지 못했어요 (export default 또는 App 필요)"); } var el = document.getElementById("root"); ReactDOM.createRoot(el).render(React.createElement(C)); })();';
      var s = document.createElement('script');
      s.textContent = out;
      document.body.appendChild(s);
    } catch (e) {
      banner('React 변환 오류: ' + (e && e.message ? e.message : e));
      document.getElementById('root').innerHTML = '<div class="nox-offline">코드를 실행하지 못했어요. 코드 탭에서 확인하세요.</div>';
    }
  }
  window.addEventListener('error', function(e){ if (e && e.message) banner('JS 오류: ' + e.message); });
})();
</script>
</body></html>"""
}
