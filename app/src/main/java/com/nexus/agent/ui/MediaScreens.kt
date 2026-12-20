package com.nexus.agent.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.ChatAttachment
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.nexus.agent.agent.AgnesApi
import com.nexus.agent.agent.DeviceTools
import com.nexus.agent.agent.GeneratedFileAttachment
import com.nexus.agent.ai.ImageRouting
import com.nexus.agent.ai.NanoBananaApi
import com.nexus.agent.agent.AgnesFeedback
import com.nexus.agent.agent.AgnesVideoRequest
import com.nexus.agent.agent.VideoEditMath
import com.nexus.agent.agent.VideoEditor
import com.nexus.agent.agent.VideoFeedback
import com.nexus.agent.agent.VideoMode
import com.nexus.agent.agent.VideoChat
import com.nexus.agent.agent.VideoRouting
import com.nexus.agent.ai.LlmRequest
import com.nexus.agent.data.LibraryItem
import com.nexus.agent.data.LibraryKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ─────────────────────────── 1.0.36 동영상 탭 (제미나이식 대화형 동영상 만들기) ───────────────────────────

/**
 * 1.0.36 — 제미나이처럼 생긴 일반 대화형 동영상 화면.
 *  - 상단: 미니멀 헤더(`동영상` + 현재 엔진·길이·비율 칩 + `고급 설정` 접이식)
 *  - 가운데: 일반 채팅과 같은 말풍선 목록(요청 + 동영상 미리보기·다운로드 카드)
 *  - 하단: 일반 채팅과 같은 캡슐 입력 바(+ 첨부 · 입력 · 전송) + 첨부 칩(오른쪽 ✕ 삭제)
 * 연속 대화는 [com.nexus.agent.agent.VideoChatStore] 가 [com.nexus.agent.agent.VideoChatRunner] 로 처리하고
 * 대화는 같은 대화 목록에 mode="video" 로 기록된다.
 */
@Composable
fun VideoScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val store = app.videoChat
    val messages by store.messages.collectAsState()
    val running by store.running.collectAsState()
    val status by store.status.collectAsState()
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val hasAgnes = remember(keyVer) { app.agnes.hasKey() }
    val hasZhipu = remember(keyVer) { app.zhipu.hasKey() }
    val engine = remember(ver) { app.settings.videoEngine }
    val seconds = remember(ver) { app.settings.videoSeconds }
    val aspect = remember(ver) { app.settings.videoAspect }
    val agentName = remember(ver) { app.settings.agentNameOr() }
    var input by rememberSaveable { mutableStateOf("") }
    var attachments by remember { mutableStateOf<List<ChatAttachment>>(emptyList()) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    // 1.0.36 — 사진·동영상·파일까지 일반 파일 첨부처럼 추가하고, 첨부 칩의 ✕ 로 즉시 삭제한다
    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val att = AttachmentReader.read(context, uri)
            if (att != null) attachments = attachments + att else activity.toast("파일을 읽지 못했어요")
        }
    }

    fun send() {
        val t = input.trim()
        if (t.isEmpty() && attachments.isEmpty()) return
        store.send(t, attachments, seconds, aspect)
        input = ""
        attachments = emptyList()
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        // ── 미니멀 헤더: 동영상 + 현재 엔진 · 길이 · 비율 + 고급 설정(접이식) ──
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("동영상", color = NexusColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)
            Spacer(Modifier.width(8.dp))
            Badge(VideoRouting.engineLabel(engine), NexusColors.Violet)
            Spacer(Modifier.width(5.dp))
            Badge("${seconds}초 · $aspect", NexusColors.Dim)
            Spacer(Modifier.weight(1f))
            if (messages.isNotEmpty() && !running) {
                CircleButton(Glyph.PLUS, { store.clear() }, size = 30.dp, bg = Color.Transparent, fg = NexusColors.Dim, iconSize = 15.dp)
                Spacer(Modifier.width(2.dp))
            }
            CircleButton(Glyph.LIBRARY, { go(Screen.LIBRARY) }, size = 30.dp, bg = Color.Transparent, fg = NexusColors.Dim, iconSize = 15.dp)
            Spacer(Modifier.width(2.dp))
            Row(
                Modifier.clip(RoundedCornerShape(50)).bouncyClick { advanced = !advanced }.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.GEAR, if (advanced) NexusColors.Mist else NexusColors.Dim, size = 13.dp)
                Spacer(Modifier.width(4.dp))
                Text("고급 설정", color = if (advanced) NexusColors.Text else NexusColors.Dim, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(2.dp))
                GlyphIcon(Glyph.DOWN, NexusColors.Faint, size = 11.dp, modifier = Modifier.rotate(if (advanced) 180f else 0f))
            }
        }
        AnimatedVisibility(
            visible = advanced,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            VideoAdvancedPanel(app, engine, seconds, aspect, hasAgnes, hasZhipu, go)
        }

        // ── 가운데: 말풍선 리스트 (일반 채팅과 동일한 Bubble 재사용) ──
        if (messages.isEmpty() && !running) {
            VideoEmptyState(Modifier.weight(1f).fillMaxWidth()) { prompt -> store.send(prompt, emptyList(), seconds, aspect) }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(top = 10.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(messages, key = { i, it -> "$i-${it.time}" }) { _, item ->
                    Bubble(
                        item = item,
                        agentName = agentName,
                        go = go,
                        canRegenerate = false,
                        onRegenerate = {},
                    )
                }
                if (running) {
                    item(key = "video-running") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallSpinner(NexusColors.Mist, 15.dp)
                            Text(status.ifBlank { "동영상을 만드는 중…" }, color = NexusColors.Dim, fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }

        // 1.0.36 — 첨부 파일/사진/동영상 칩: 일반 채팅과 동일한 모양, 오른쪽 ✕ 를 누르면 즉시 제거
        AttachmentChipRow(
            attachments = attachments,
            onRemove = { a -> attachments = attachments - a },
            modifier = Modifier.padding(bottom = 4.dp),
        )

        // ── 하단: 일반 채팅과 동일한 캡슐 입력 바 (+ 첨부 · 텍스트 · 전송) ──
        ImageComposer(
            input = input,
            onInput = { input = it },
            running = running,
            enabled = input.isNotBlank() || attachments.isNotEmpty(),
            placeholder = "무엇을 영상으로 만들어볼까요? 예: 비 젖은 미래 도시를 달리는 은색 스포츠카",
            onAttach = { runCatching { pickFile.launch(arrayOf("*/*")) } },
            onSend = { send() },
            onStop = { store.stop() },
        )
    }
}

/** 1.0.36 — 동영상 화면 고급 설정(접이식): 엔진 · 길이 · 비율 칩 + 키 연결 안내 */
@Composable
private fun VideoAdvancedPanel(
    app: NexusApp,
    engine: String,
    seconds: Int,
    aspect: String,
    hasAgnes: Boolean,
    hasZhipu: Boolean,
    go: (Screen) -> Unit,
) {
    ClaudeCard(padding = 12.dp) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("엔진", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
            VideoRouting.OPTIONS.forEach { o -> SlimChip(o.label, engine == o.id) { app.settings.videoEngine = o.id } }
        }
        Spacer(Modifier.height(4.dp))
        Text(VideoRouting.optionHint(engine), color = NexusColors.Faint, fontSize = 11.5.sp)
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("길이", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
            VideoChat.QUICK_SECONDS.forEach { sec -> SlimChip("${sec}초", seconds == sec) { app.settings.videoSeconds = sec } }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("비율", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
            VideoChat.QUICK_RATIOS.forEach { r -> SlimChip(r, aspect == r) { app.settings.videoAspect = r } }
        }
        Spacer(Modifier.height(8.dp))
        val hint = when {
            !hasAgnes && !hasZhipu -> "동영상 API 키가 없어요 → 설정에서 Agnes 또는 무료 Zhipu 키를 연결해 주세요"
            !hasAgnes && hasZhipu -> "Agnes 키 없음 → 무료 Zhipu CogVideoX-Flash로 자동 생성"
            hasAgnes && !hasZhipu -> "Agnes AI 우선 생성 (Zhipu 키를 넣으면 503 대기열 혼잡 시 무료 폴백)"
            else -> "Agnes AI 우선 → 503·실패 시 무료 Zhipu CogVideoX-Flash 자동 폴백"
        }
        Text(hint, color = NexusColors.Faint, fontSize = 11.5.sp, lineHeight = 16.sp)
        if (!hasAgnes || !hasZhipu) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!hasAgnes) ClaudeButton("Agnes 키 연결", { SettingsFocus.request("agnes"); go(Screen.SETTINGS) }, compact = true, glyph = Glyph.KEY)
                if (!hasZhipu) ClaudeButton("Zhipu 키 연결", { go(Screen.SETTINGS) }, compact = true, glyph = Glyph.KEY)
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}

/** 1.0.36 — 빈 동영상 대화 화면: 새 영상 만들기 + 바로 눌러 볼 영상 제안 */
@Composable
private fun VideoEmptyState(modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    val suggestions = remember {
        listOf(
            "비 젖은 미래 도시를 달리는 은색 스포츠카",
            "노을 진 바다 위를 나는 고래",
            "블래키가 밤 숲을 달리는 모습",
            "우주복 입은 고양이가 달 표면을 걷는 장면",
        )
    }
    Column(
        modifier.padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel2),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.VIDEO, NexusColors.Violet, size = 22.dp) }
        Spacer(Modifier.height(12.dp))
        Text("새 영상 만들기", color = NexusColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.35).sp)
        Spacer(Modifier.height(4.dp))
        Text(
            "채팅하듯 말하면 바로 동영상을 만들고, 이어서 수정도 할 수 있어요",
            color = NexusColors.Dim, fontSize = 12.5.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            suggestions.forEach { s ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1B1B1F)).bouncyClick { onPick(s) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.VIDEO, NexusColors.Dim, size = 14.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(s, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 13.5.sp, letterSpacing = (-0.1).sp)
                }
            }
        }
    }
}

// ─────────────────────────── 1.0.35 이미지 탭 (제미나이식 대화형 이미지 만들기 + 이미지 오류·폴백 보강) ───────────────────────────

/**
 * 1.0.35 — 제미나이(Gemini)처럼 생긴 평범한 채팅 화면에서 이미지를 만든다.
 *  - 상단: 미니멀 헤더(`이미지` + 현재 엔진·비율 칩 + `고급 설정` 접이식 패널)
 *  - 가운데: 일반 채팅과 같은 말풍선 목록(내가 친 요청 + 첨부 사진 미리보기 + AI가 만든 이미지 카드)
 *  - 하단: 일반 채팅과 같은 캡슐 입력 바(`+` 사진 첨부 · 텍스트 입력 · 전송)
 * 연속 대화는 [com.nexus.agent.agent.ImageChatStore] 가 [com.nexus.agent.agent.ImageChatRunner] 로 처리해
 * "블래키 그려줘" → "이제 밤하늘 배경으로 바꿔줘" 가 자연스럽게 이어진다.
 */
@Composable
fun ImageScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val store = app.imageChat
    val messages by store.messages.collectAsState()
    val running by store.running.collectAsState()
    val status by store.status.collectAsState()
    val ver by app.settings.version.collectAsState()
    val keyVer by app.secure.version.collectAsState()
    val hasKey = remember(keyVer) { app.imageRouter.hasGemini() }
    val hasCfKey = remember(keyVer) { app.imageRouter.hasCloudflare() }
    val engine = remember(ver) { app.settings.imageEngine }
    val model = remember(ver) { app.settings.imageModel }
    val ratio = remember(ver) { app.settings.imageRatio }
    val agentName = remember(ver) { app.settings.agentNameOr() }
    var input by rememberSaveable { mutableStateOf("") }
    var attachments by remember { mutableStateOf<List<ChatAttachment>>(emptyList()) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()

    fun addAttachment(uri: Uri) {
        val att = AttachmentReader.read(context, uri)
        if (att != null) attachments = attachments + att else activity.toast("이미지를 읽지 못했어요")
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) addAttachment(uri)
    }

    fun send() {
        val t = input.trim()
        if (t.isEmpty() && attachments.isEmpty()) return
        store.send(t, attachments, ratio)
        input = ""
        attachments = emptyList()
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(Modifier.fillMaxSize()) {
        // ── 미니멀 헤더: 이미지 + 현재 엔진 · 비율 칩 + 고급 설정(접이식) ──
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("이미지", color = NexusColors.Text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)
            Spacer(Modifier.width(8.dp))
            Badge(ImageRouting.engineLabel(engine), NexusColors.Mist)
            Spacer(Modifier.width(5.dp))
            Badge(ratio, NexusColors.Dim)
            Spacer(Modifier.weight(1f))
            if (messages.isNotEmpty() && !running) {
                CircleButton(Glyph.PLUS, { store.clear() }, size = 30.dp, bg = Color.Transparent, fg = NexusColors.Dim, iconSize = 15.dp)
                Spacer(Modifier.width(2.dp))
            }
            CircleButton(Glyph.LIBRARY, { go(Screen.LIBRARY) }, size = 30.dp, bg = Color.Transparent, fg = NexusColors.Dim, iconSize = 15.dp)
            Spacer(Modifier.width(2.dp))
            Row(
                Modifier.clip(RoundedCornerShape(50)).bouncyClick { advanced = !advanced }.padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlyphIcon(Glyph.GEAR, if (advanced) NexusColors.Mist else NexusColors.Dim, size = 13.dp)
                Spacer(Modifier.width(4.dp))
                Text("고급 설정", color = if (advanced) NexusColors.Text else NexusColors.Dim, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.width(2.dp))
                GlyphIcon(Glyph.DOWN, NexusColors.Faint, size = 11.dp, modifier = Modifier.rotate(if (advanced) 180f else 0f))
            }
        }
        // 고급 설정: 엔진 · 모델 · 비율 칩 (접으면 사라져 평범한 채팅 화면처럼 보인다)
        AnimatedVisibility(
            visible = advanced,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            ImageAdvancedPanel(app, engine, model, ratio, hasKey, hasCfKey, go)
        }

        // ── 가운데: 말풍선 리스트 (일반 채팅과 동일한 Bubble 재사용) ──
        if (messages.isEmpty() && !running) {
            ImageEmptyState(Modifier.weight(1f).fillMaxWidth()) { prompt -> store.send(prompt, emptyList(), ratio) }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(top = 10.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                itemsIndexed(messages, key = { i, it -> "$i-${it.time}" }) { _, item ->
                    Bubble(
                        item = item,
                        agentName = agentName,
                        go = go,
                        canRegenerate = false,
                        onRegenerate = {},
                    )
                }
                if (running) {
                    item(key = "image-running") {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SmallSpinner(NexusColors.Mist, 15.dp)
                            Text(status.ifBlank { "이미지를 그리는 중…" }, color = NexusColors.Dim, fontSize = 12.5.sp)
                        }
                    }
                }
            }
        }

        // 1.0.36 — 첨부 사진 칩을 일반 채팅과 동일한 모양·UX 로 통일 (오른쪽 ✕ 누르면 즉시 제거)
        AttachmentChipRow(
            attachments = attachments,
            onRemove = { a -> attachments = attachments - a },
            modifier = Modifier.padding(bottom = 4.dp),
        )

        // ── 하단: 일반 채팅과 동일한 캡슐 입력 바 (+ 사진 첨부 · 텍스트 · 전송) ──
        ImageComposer(
            input = input,
            onInput = { input = it },
            running = running,
            enabled = input.isNotBlank() || attachments.isNotEmpty(),
            placeholder = "무엇을 그려볼까요? 예: 블래키가 밤하늘 아래 서 있는 모습",
            onAttach = { runCatching { pickImage.launch("image/*") } },
            onSend = { send() },
            onStop = { store.stop() },
        )
    }
}

/** 1.0.35 — 이미지 화면 고급 설정(접이식): 엔진 · 모델 · 비율 칩 + 폴백 안내 */
@Composable
private fun ImageAdvancedPanel(
    app: NexusApp,
    engine: String,
    model: String,
    ratio: String,
    hasKey: Boolean,
    hasCfKey: Boolean,
    go: (Screen) -> Unit,
) {
    ClaudeCard(padding = 12.dp) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("엔진", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
            ImageRouting.OPTIONS.forEach { o -> SlimChip(o.label, engine == o.id) { app.settings.imageEngine = o.id } }
        }
        if (engine == ImageRouting.AUTO || engine == ImageRouting.NANO) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("모델", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                NanoBananaApi.MODELS.forEach { m -> SlimChip(m.label, model == m.id) { app.settings.imageModel = m.id } }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("비율", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
            NanoBananaApi.ASPECT_RATIOS.forEach { r -> SlimChip(r, ratio == r) { app.settings.imageRatio = r } }
        }
        Spacer(Modifier.height(8.dp))
        val hint = when {
            !hasKey && hasCfKey -> "Gemini 키 없음 → Cloudflare FLUX → Pollinations 자동 폴백"
            !hasKey && !hasCfKey -> "Gemini·Cloudflare 키 없음 → Pollinations(키 없이 무료)로 자동 생성"
            else -> "Gemini 한도(429)·실패 시 Cloudflare FLUX → Pollinations 로 자동 폴백"
        }
        Text(hint, color = NexusColors.Faint, fontSize = 11.5.sp, lineHeight = 16.sp)
        if (!hasKey) {
            Spacer(Modifier.height(8.dp))
            ClaudeButton("Gemini 키 연결해서 나노바나나 쓰기", {
                SettingsFocus.request("gemini")
                go(Screen.SETTINGS)
            }, compact = true, glyph = Glyph.KEY)
        }
    }
    Spacer(Modifier.height(6.dp))
}

/** 1.0.35 — 빈 이미지 대화 화면: 무엇을 그려볼까요? + 바로 눌러 볼 그림 제안 */
@Composable
private fun ImageEmptyState(modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    val suggestions = remember {
        listOf(
            "블래키가 밤 숲에 서 있는 모습",
            "우주복 입은 고양이",
            "노을 진 미래 도시",
            "귀여운 아기 드래곤",
        )
    }
    Column(
        modifier.padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel2),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(Glyph.PHOTO, NexusColors.Mist, size = 22.dp) }
        Spacer(Modifier.height(12.dp))
        Text("무엇을 그려볼까요?", color = NexusColors.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.35).sp)
        Spacer(Modifier.height(4.dp))
        Text(
            "채팅하듯 말하면 바로 이미지를 그리고, 이어서 수정도 할 수 있어요",
            color = NexusColors.Dim, fontSize = 12.5.sp, lineHeight = 18.sp, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            suggestions.forEach { s ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1B1B1F)).bouncyClick { onPick(s) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlyphIcon(Glyph.PHOTO, NexusColors.Dim, size = 14.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(s, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 13.5.sp, letterSpacing = (-0.1).sp)
                }
            }
        }
    }
}

/** 1.0.35/1.0.36 — 일반 채팅(InputBar)과 같은 스타일의 미디어(이미지·동영상) 대화 캡슐 입력 바 */
@Composable
fun ImageComposer(
    input: String,
    onInput: (String) -> Unit,
    running: Boolean,
    enabled: Boolean,
    onAttach: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    placeholder: String = "무엇을 그려볼까요? 예: 블래키가 밤하늘 아래 서 있는 모습",
) {
    var focused by remember { mutableStateOf(false) }
    val borderAlpha by animateFloatAsState(if (focused) 0.30f else 0.0f, tween(260, easing = NexusMotion.EaseOut), label = "imgBorder")
    val shape = RoundedCornerShape(24.dp)
    Row(
        Modifier.padding(top = 4.dp, bottom = 10.dp).fillMaxWidth().heightIn(min = 46.dp)
            .glow(NexusColors.Mist, radius = 18.dp, corner = 24.dp, alpha = 0.06f + borderAlpha * 0.4f)
            .shadow(
                if (focused) 6.dp else 3.dp, shape,
                ambientColor = NexusColors.Mist.copy(alpha = 0.16f + borderAlpha), spotColor = Color.Black.copy(alpha = 0.3f),
            )
            .clip(shape).background(Color(0xFF1F1F23))
            .border(0.8.dp, NexusColors.Mist.copy(alpha = borderAlpha), shape)
            .padding(start = 5.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircleButton(Glyph.PLUS, onAttach, size = 34.dp, bg = Color.Transparent, fg = NexusColors.Dim, iconSize = 18.dp)
        BasicTextField(
            value = input,
            onValueChange = { next ->
                when {
                    ComposerHelper.shouldSendOnDoubleEnter(input, next) -> {
                        onInput(ComposerHelper.stripTrailingNewlines(next))
                        onSend()
                    }
                    ComposerHelper.isBlankDoubleEnter(input, next) -> onInput(ComposerHelper.stripTrailingNewlines(next))
                    else -> onInput(next)
                }
            },
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 8.dp).onFocusChanged { focused = it.isFocused },
            textStyle = TextStyle(color = NexusColors.Text, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = (-0.15).sp),
            cursorBrush = SolidColor(NexusColors.Mist),
            maxLines = 5,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            decorationBox = { inner ->
                Box {
                    if (input.isEmpty()) {
                        Text(
                            placeholder,
                            color = NexusColors.Faint, fontSize = 14.sp, letterSpacing = (-0.15).sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                    inner()
                }
            },
        )
        Spacer(Modifier.width(2.dp))
        when {
            running -> CircleButton(Glyph.STOP, onStop, size = 34.dp, bg = NexusColors.Mist, fg = Color(0xFF0B0B0E), iconSize = 13.dp)
            else -> CircleButton(
                Glyph.SEND, onSend, size = 34.dp,
                bg = if (enabled) NexusColors.Mist else NexusColors.Panel3,
                fg = if (enabled) Color(0xFF0B0B0E) else NexusColors.Faint,
                iconSize = 16.dp, enabled = enabled,
            )
        }
    }
}

// ─────────────────────────── 공통 미리보기 도우미 ───────────────────────────

@Composable
fun VideoPlayer(file: File, modifier: Modifier = Modifier) {
    AndroidView(
        modifier = modifier,
        factory = { ctx -> VideoView(ctx) },
        update = { view ->
            val tag = file.absolutePath + ":" + file.lastModified()
            if (view.tag != tag) {
                view.tag = tag
                runCatching {
                    view.setOnPreparedListener { mp -> mp.isLooping = true; runCatching { view.start() } }
                    view.setVideoPath(file.absolutePath)
                }
            }
        },
    )
}

@Composable
fun ImagePreview(file: File, modifier: Modifier = Modifier, crop: Boolean = false) {
    // 1.0.38 — 방금 저장된 파일도 길이·수정시각까지 키에 넣어 캐시된 null/빈 화면이 남지 않고 즉시 디코딩·표시되게 한다
    val bmp = remember(file.absolutePath, file.length(), file.lastModified()) { VideoEditor.decodeBitmap(file, 1200) }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = if (crop) ContentScale.Crop else ContentScale.Fit,
            modifier = modifier.background(Color(0xFF0E0E12)),
        )
    } else {
        Box(modifier.background(NexusColors.Panel2), contentAlignment = Alignment.Center) {
            Text("이미지를 표시할 수 없어요", color = NexusColors.Dim, fontSize = 12.sp)
        }
    }
}

@Composable
fun ImagePreviewB64(b64: String, modifier: Modifier = Modifier) {
    val bmp = remember(b64) { runCatching { BitmapFactory.decodeByteArray(Base64.decode(b64, Base64.DEFAULT), 0, Base64.decode(b64, Base64.DEFAULT).size) }.getOrNull() }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
            modifier = modifier.background(Color(0xFF0E0E12)),
        )
    } else {
        Box(modifier.background(NexusColors.Panel2), contentAlignment = Alignment.Center) {
            Text("이미지를 표시할 수 없어요", color = NexusColors.Dim, fontSize = 12.sp)
        }
    }
}

/** 사진 URI를 최대 [maxDim]px JPEG Base64로 줄여 읽는다. */
fun uriToJpegB64(context: Context, uri: Uri, maxDim: Int = 1024): String? = runCatching {
    val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
    val bmp: Bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val b64 = Base64.encodeToString(VideoEditor.bitmapJpeg(bmp, 86), Base64.NO_WRAP)
    bmp.recycle()
    b64
}.getOrNull()

/** 파일 이름 안전 정리 (라이브러리와 같은 규칙) */
private object LibraryCodecSafe {
    fun name(raw: String, fallback: String): String {
        val base = raw.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.replace(Regex("[^A-Za-z0-9._\\-가-힣 ]"), "_").trim('.', ' ', '_')
        return cleaned.ifBlank { fallback }.take(80).let { if (it.contains('.')) it else "$it.mp4" }
    }
}
