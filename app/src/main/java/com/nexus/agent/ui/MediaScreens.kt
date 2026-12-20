package com.nexus.agent.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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

// ─────────────────────────── 1.0.23 동영상 탭 (Agnes 단일 엔진 + 편집 + AI 피드백) ───────────────────────────

@Composable
fun VideoScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyVer by app.secure.version.collectAsState()
    val ver by app.settings.version.collectAsState()
    val hasAgnes = remember(keyVer) { app.agnes.hasKey() }
    val hasZhipu = remember(keyVer) { app.zhipu.hasKey() }
    var engine by remember(ver) { mutableStateOf(app.settings.videoEngine) }
    val items by app.library.items.collectAsState()
    val videos = remember(items) { items.filter { it.kind == LibraryKind.VIDEO } }
    val scroll = rememberScrollState()

    var prompt by remember { mutableStateOf("") }
    var seconds by remember { mutableIntStateOf(5) }
    var aspect by remember { mutableStateOf("16:9") }
    var mode by remember { mutableStateOf(VideoMode.TEXT) }
    var frameB64 by remember { mutableStateOf<String?>(null) }
    var frameName by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }
    var lastVideoId by remember { mutableStateOf<Long?>(null) }

    var editId by remember { mutableStateOf<Long?>(null) }
    val editItem = remember(items, editId) { items.firstOrNull { it.id == editId } ?: videos.firstOrNull() }
    val editFile = remember(editItem?.id, editItem?.path) { editItem?.let { app.library.fileOf(it) } }
    val editMeta = remember(editItem?.id, editItem?.path) { editFile?.let { VideoEditor.meta(it) } }
    var startFrac by remember { mutableFloatStateOf(0f) }
    var endFrac by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(editItem?.id) { startFrac = 0f; endFrac = 1f }
    var snapshotFile by remember { mutableStateOf<File?>(null) }
    var feedback by remember { mutableStateOf<VideoFeedback?>(null) }
    var improvedPrompt by remember { mutableStateOf("") }
    var feedbackError by remember { mutableStateOf("") }

    val pickFrame = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val b64 = uriToJpegB64(context, uri, 1024)
            if (b64 != null) { frameB64 = b64; frameName = "선택한 이미지" } else activity.toast("이미지를 읽지 못했어요")
        }
    }
    val importVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = AttachmentReader.fileName(context, uri)
            scope.launch {
                busy = true; errorText = ""; statusText = "영상을 가져오는 중…"
                val item = withContext(Dispatchers.IO) {
                    runCatching {
                        val target = app.library.newFile(LibraryCodecSafe.name(name, "video.mp4"))
                        context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { out -> input.copyTo(out) } }
                        app.library.register(target, LibraryCodecSafe.name(name, "video.mp4"), "가져온 동영상")
                    }.getOrNull()
                }
                if (item != null) { editId = item.id; lastVideoId = item.id; statusText = "가져옴: ${item.name}" }
                else { errorText = "영상을 가져오지 못했어요."; statusText = "" }
                busy = false
            }
        }
    }

    fun generate() {
        val p = prompt.trim()
        if (p.isEmpty()) { errorText = "영상 프롬프트를 먼저 적어 주세요."; return }
        if (busy) return
        busy = true; errorText = ""; feedbackError = ""; statusText = "동영상 작업을 준비하는 중…"
        val dataUri = frameB64?.let { "data:image/jpeg;base64,$it" }
        val req = when (mode) {
            VideoMode.TEXT -> AgnesVideoRequest(p, seconds, aspect, VideoMode.TEXT)
            VideoMode.KEYFRAME -> AgnesVideoRequest(p, seconds, aspect, VideoMode.KEYFRAME, firstFrame = dataUri)
            VideoMode.REFERENCE -> AgnesVideoRequest(p, seconds, aspect, VideoMode.REFERENCE, images = listOfNotNull(dataUri))
        }
        scope.launch {
            var outFile: File? = null
            runCatching {
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val file = app.library.newFile("agnes_$ts.mp4")
                outFile = file
                // 1.0.33 — Agnes 503 재시도 + 무료 Zhipu CogVideoX-Flash 자동 폴백 + 시각적 외형 묘사 확장은 VideoRouter 가 처리
                val out = app.videoRouter.generate(req, file) { msg -> statusText = msg }
                val item = withContext(Dispatchers.IO) { app.library.register(file, "영상_$ts.mp4", out.engineLabel, p) } ?: error("라이브러리에 저장하지 못했어요.")
                lastVideoId = item.id
                editId = item.id
                val note = if (out.note.isNotBlank()) " ${out.note}" else ""
                statusText = "${out.engineLabel}로 완성!$note 라이브러리에 저장했어요. 아래에서 자르거나 AI 피드백을 받아 보세요."
            }.onFailure { e ->
                if (e is CancellationException) throw e
                outFile?.takeIf { it.exists() && it.length() == 0L }?.let { runCatching { it.delete() } }
                errorText = e.message ?: "영상 생성에 실패했어요."
                statusText = ""
            }
            busy = false
        }
    }

    fun trimVideo() {
        val item = editItem ?: return
        val m = editMeta ?: return
        if (busy) return
        val (startMs, endMs) = VideoEditMath.trimRange(m.durationMs, startFrac, endFrac)
        busy = true; errorText = ""; statusText = "구간을 자르는 중…"
        scope.launch {
            val src = app.library.fileOf(item)
            val dst = app.library.newFile(VideoEditMath.trimmedName(item.name))
            val ok = withContext(Dispatchers.IO) { VideoEditor.trim(src, dst, startMs, endMs) }
            if (ok) {
                val newItem = withContext(Dispatchers.IO) { app.library.register(dst, dst.name, "동영상 편집", item.prompt) }
                if (newItem != null) {
                    lastVideoId = newItem.id; editId = newItem.id
                    statusText = "${VideoEditMath.timeLabel(startMs)} ~ ${VideoEditMath.timeLabel(endMs)} 구간을 잘라 저장했어요 (${newItem.name})"
                } else { errorText = "잘라낸 영상을 저장하지 못했어요."; statusText = "" }
            } else {
                runCatching { dst.delete() }
                errorText = "자르기에 실패했어요. 구간을 조금 바꿔 다시 시도해 보세요."
                statusText = ""
            }
            busy = false
        }
    }

    fun extractFrames() {
        val item = editItem ?: return
        if (busy) return
        busy = true; errorText = ""; statusText = "주요 프레임을 뽑는 중…"
        scope.launch {
            val src = app.library.fileOf(item)
            val framesDir = File(app.library.dir(), "frames")
            val files = withContext(Dispatchers.IO) { VideoEditor.extractFrames(src, framesDir, 4) }
            if (files.isEmpty()) {
                errorText = "프레임을 뽑지 못했어요."
                statusText = ""
            } else {
                val added = withContext(Dispatchers.IO) {
                    files.mapNotNull { f -> app.library.addFile(f, f.name, "프레임 추출", item.prompt).also { runCatching { f.delete() } } }
                }
                snapshotFile = added.firstOrNull()?.let { app.library.fileOf(it) }
                statusText = "주요 프레임 ${added.size}장을 라이브러리에 저장했어요."
            }
            busy = false
        }
    }

    fun askFeedback() {
        val item = editItem ?: return
        if (busy) return
        busy = true; errorText = ""; feedbackError = ""; statusText = "주요 프레임을 뽑아 AI에게 보여 주는 중…"
        scope.launch {
            runCatching {
                val src = app.library.fileOf(item)
                val frames = withContext(Dispatchers.IO) { VideoEditor.frameJpegsB64(src, 4) }
                if (frames.isEmpty()) error("영상에서 프레임을 뽑지 못했어요.")
                statusText = "AI가 구도·움직임·프롬프트를 살펴보는 중…"
                val metaText = editMeta?.let { "${VideoEditMath.timeLabel(it.durationMs)} · ${it.width}x${it.height}" }.orEmpty()
                val reply = app.router.complete(
                    requireVision = true,
                    hedgeAfterMs = 8_000L,
                    attemptTimeoutMs = 45_000L,
                ) { llm ->
                    LlmRequest(
                        system = AgnesFeedback.system(app.settings.agentNameOr()),
                        user = AgnesFeedback.user(item.prompt.ifBlank { prompt }, metaText, frames.size),
                        imagesJpegB64 = if (llm.vision) frames else emptyList(),
                        json = false, temperature = 0.5, maxTokens = 800,
                    )
                }
                val fb = AgnesFeedback.parse(reply.text)
                feedback = fb
                improvedPrompt = fb.improvedPrompt
                statusText = "피드백이 도착했어요. 개선 프롬프트로 바로 다시 만들 수 있어요."
            }.onFailure { e ->
                if (e is CancellationException) throw e
                feedbackError = e.message ?: "AI 피드백을 받지 못했어요."
                statusText = ""
            }
            busy = false
        }
    }

    fun applyPrompt(improved: String, keyframeContinue: Boolean) {
        val p = improved.trim()
        if (p.isEmpty()) { activity.toast("개선 프롬프트가 비어 있어요"); return }
        prompt = p
        frameB64 = null
        if (keyframeContinue) {
            val item = editItem
            if (item == null) { mode = VideoMode.TEXT } else {
                scope.launch {
                    val src = app.library.fileOf(item)
                    val m = withContext(Dispatchers.IO) { VideoEditor.meta(src) }
                    val bmp = withContext(Dispatchers.IO) { VideoEditor.frameBitmap(src, ((m?.durationMs ?: 0L) - 150L).coerceAtLeast(0L), 1024) }
                    if (bmp != null) {
                        frameB64 = VideoEditor.bitmapB64(bmp, 82); frameName = "마지막 프레임"; bmp.recycle()
                        mode = VideoMode.KEYFRAME
                        statusText = "마지막 프레임을 첫 프레임으로 넣었어요. 위에서 생성을 누르면 이어서 만들어요."
                    } else { mode = VideoMode.TEXT; statusText = "개선 프롬프트를 넣었어요. 위에서 생성을 눌러 주세요." }
                }
            }
        } else {
            mode = VideoMode.TEXT
            statusText = "개선 프롬프트를 넣었어요. 위에서 생성을 눌러 주세요."
        }
        scope.launch { scroll.animateScrollTo(0) }
    }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader(
            "동영상",
            "Agnes AI(agnes-video-2.5-flash) 우선, 503·실패·키 없음이면 무료 Zhipu CogVideoX-Flash로 자동 폴백해 4~12초 영상을 만들고 자르기·프레임 추출·AI 피드백까지 한곳에서 해요.",
            trailing = { if (videos.isNotEmpty()) Badge("${videos.size}개", NexusColors.Dim) },
        )
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!hasAgnes && !hasZhipu) {
                AgnesKeyGuide(go, "동영상 생성·편집")
            } else {
                ClaudeCard {
                    Text("새 영상 만들기", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("엔진", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                        VideoRouting.OPTIONS.forEach { o -> SlimChip(o.label, engine == o.id) { engine = o.id; app.settings.videoEngine = o.id } }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(VideoRouting.optionHint(engine), color = NexusColors.Faint, fontSize = 11.5.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = prompt, onValueChange = { prompt = it },
                        modifier = Modifier.fillMaxWidth(), minLines = 3, maxLines = 6,
                        placeholder = { Text("예: 비 젖은 미래 도시 거리를 달리는 은색 스포츠카, 네온 반사, 시네마틱 카메라 무브", fontSize = 12.5.sp) },
                        textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                        shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("방식", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                        VideoMode.values().forEach { m -> SlimChip(m.label, mode == m) { mode = m } }
                    }
                    if (mode != VideoMode.TEXT) {
                        Spacer(Modifier.height(8.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ClaudeButton(if (mode == VideoMode.KEYFRAME) "첫 프레임 선택" else "참고 이미지 선택", {
                                runCatching { pickFrame.launch("image/*") }
                            }, compact = true, glyph = Glyph.LIBRARY)
                            if (frameB64 != null) {
                                Text(frameName.ifBlank { "이미지 선택됨" }, color = NexusColors.Dim, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                ClaudeButton("빼기", { frameB64 = null; frameName = "" }, compact = true)
                            } else {
                                Text(mode.hint, color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                            }
                        }
                        if (frameB64 != null) {
                            Spacer(Modifier.height(6.dp))
                            ImagePreviewB64(frameB64!!, Modifier.fillMaxWidth().height(130.dp).clip(RoundedCornerShape(11.dp)))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("길이", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                        listOf(4, 5, 6, 8, 10, 12).forEach { sec -> SlimChip("${sec}초", seconds == sec) { seconds = sec } }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("비율", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                        listOf("16:9", "9:16", "1:1", "4:3").forEach { r -> SlimChip(r, aspect == r) { aspect = r } }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClaudeButton(if (busy) "만드는 중…" else "생성", { generate() }, primary = true, glyph = Glyph.SPARKLE, enabled = !busy && prompt.isNotBlank())
                        if (busy) SmallSpinner(NexusColors.Mist, 14.dp)
                        Text("${VideoRouting.engineLabel(engine)} · 720P", color = NexusColors.Faint, fontSize = 11.5.sp)
                    }
                }
            }

            // 진행 상태·오류
            if (busy || statusText.isNotBlank()) HintLine(statusText)
            if (errorText.isNotBlank()) HintLine(errorText, error = true)
            if (feedbackError.isNotBlank()) HintLine(feedbackError, error = true)

            // 방금 만든 영상
            val lastVideo = lastVideoId?.let { id -> items.firstOrNull { it.id == id } }
            if (lastVideo != null) {
                val file = app.library.fileOf(lastVideo)
                ClaudeCard(padding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlyphIcon(Glyph.VIDEO, NexusColors.Mist, size = 16.dp)
                        Spacer(Modifier.width(7.dp))
                        Text(lastVideo.name, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Badge("라이브러리 저장됨", NexusColors.Mist)
                    }
                    Spacer(Modifier.height(8.dp))
                    VideoPlayer(file, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(11.dp)).background(Color.Black))
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("공유", { if (!VideoEditor.shareFile(context, file, "video/mp4")) activity.toast("공유할 앱이 없어요") }, compact = true, glyph = Glyph.SHARE)
                        ClaudeButton("저장", {
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) { VideoEditor.exportToDownloads(context, file) }
                                statusText = msg
                            }
                        }, compact = true, glyph = Glyph.DOWNLOAD)
                        ClaudeButton("라이브러리", { go(Screen.LIBRARY) }, compact = true, glyph = Glyph.LIBRARY)
                    }
                }
            }

            // 편집 + AI 피드백
            ClaudeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("영상 편집 · AI 피드백", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                        Text("라이브러리의 영상을 골라 자르기 · 프레임 추출 · 공유하고, 프레임을 AI에게 보여 피드백을 받으세요.", color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
                    }
                    ClaudeButton("영상 가져오기", { runCatching { importVideo.launch(arrayOf("video/*")) } }, compact = true, glyph = Glyph.ATTACH, enabled = !busy)
                }
                if (videos.isEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    Text("아직 라이브러리에 영상이 없어요. 위에서 영상을 만들거나 '영상 가져오기'로 휴대폰·태블릿의 영상을 불러오세요.", color = NexusColors.Faint, fontSize = 12.sp, lineHeight = 17.5.sp)
                } else {
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        videos.take(16).forEach { v ->
                            SlimChip(v.name.take(18), editItem?.id == v.id) { editId = v.id; feedback = null; snapshotFile = null; feedbackError = "" }
                        }
                    }
                    if (editItem != null && editFile != null) {
                        Spacer(Modifier.height(10.dp))
                        VideoPlayer(editFile, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(11.dp)).background(Color.Black))
                        Spacer(Modifier.height(7.dp))
                        val total = editMeta?.durationMs ?: 0L
                        val (sMs, eMs) = VideoEditMath.trimRange(total, startFrac, endFrac)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(editItem.name, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(
                                "${VideoEditMath.timeLabel(sMs)} ~ ${VideoEditMath.timeLabel(eMs)} / 전체 ${VideoEditMath.timeLabel(total)}" +
                                    (editMeta?.let { " · ${it.width}x${it.height}" } ?: ""),
                                color = NexusColors.Faint, fontSize = 11.5.sp,
                            )
                        }
                        if (total > 0) {
                            Text("시작 ${VideoEditMath.timeLabel(sMs)}", color = NexusColors.Dim, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
                            Slider(
                                value = startFrac, valueRange = 0f..0.95f, enabled = !busy,
                                onValueChange = { v -> startFrac = v.coerceAtMost(endFrac - 0.02f) },
                                modifier = Modifier.height(26.dp),
                            )
                            Text("끝 ${VideoEditMath.timeLabel(eMs)}", color = NexusColors.Dim, fontSize = 11.5.sp)
                            Slider(
                                value = endFrac, valueRange = 0.05f..1f, enabled = !busy,
                                onValueChange = { v -> endFrac = v.coerceAtLeast(startFrac + 0.02f) },
                                modifier = Modifier.height(26.dp),
                            )
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                            ClaudeButton("구간 자르기", { trimVideo() }, primary = true, compact = true, glyph = Glyph.SCISSORS, enabled = !busy && total > 0)
                            ClaudeButton("프레임 추출", { extractFrames() }, compact = true, glyph = Glyph.LIBRARY, enabled = !busy)
                            ClaudeButton("AI 피드백", { askFeedback() }, compact = true, glyph = Glyph.SPARKLE, enabled = !busy)
                            ClaudeButton("공유", { if (!VideoEditor.shareFile(context, editFile, "video/mp4")) activity.toast("공유할 앱이 없어요") }, compact = true, glyph = Glyph.SHARE)
                            ClaudeButton("저장", {
                                scope.launch {
                                    val msg = withContext(Dispatchers.IO) { VideoEditor.exportToDownloads(context, editFile) }
                                    statusText = msg
                                }
                            }, compact = true, glyph = Glyph.DOWNLOAD)
                        }
                        snapshotFile?.let { sf ->
                            Spacer(Modifier.height(8.dp))
                            Text("뽑은 프레임 (${sf.name})", color = NexusColors.Faint, fontSize = 11.5.sp)
                            Spacer(Modifier.height(4.dp))
                            ImagePreview(sf, Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(11.dp)))
                        }
                        feedback?.let { fb ->
                            Spacer(Modifier.height(10.dp))
                            Column(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(NexusColors.Panel2).padding(12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    GlyphIcon(Glyph.SPARKLE, NexusColors.Mist, size = 14.dp)
                                    Spacer(Modifier.width(6.dp))
                                    Text("AI 피드백", color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(fb.summary, color = NexusColors.Text.copy(alpha = 0.9f), fontSize = 12.5.sp, lineHeight = 18.sp)
                                fb.tips.forEach { tip ->
                                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Top) {
                                        Box(Modifier.padding(top = 6.dp, end = 6.dp).size(3.dp).clip(RoundedCornerShape(50)).background(NexusColors.Mist))
                                        Text(tip, color = NexusColors.Dim, fontSize = 12.sp, lineHeight = 17.5.sp, modifier = Modifier.weight(1f))
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Text("개선 프롬프트", color = NexusColors.Faint, fontSize = 11.5.sp)
                                Spacer(Modifier.height(4.dp))
                                OutlinedTextField(
                                    value = improvedPrompt, onValueChange = { improvedPrompt = it },
                                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
                                    placeholder = { Text("개선 프롬프트를 다듬어 다시 만들 수 있어요", fontSize = 12.sp) },
                                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                                )
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                                    ClaudeButton("이 프롬프트로 재생성", { applyPrompt(improvedPrompt, false) }, primary = true, compact = true, glyph = Glyph.REFRESH, enabled = improvedPrompt.isNotBlank())
                                    ClaudeButton("키프레임 이어 생성", { applyPrompt(improvedPrompt, true) }, compact = true, glyph = Glyph.VIDEO, enabled = improvedPrompt.isNotBlank())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ─────────────────────────── 1.0.26 이미지 탭 (나노바나나 → Cloudflare FLUX → Pollinations 무료 통합 라우팅) ───────────────────────────

@Composable
fun ImageScreen(activity: MainActivity, go: (Screen) -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyVer by app.secure.version.collectAsState()
    val hasKey = remember(keyVer) { app.imageRouter.hasGemini() }
    val hasCfKey = remember(keyVer) { app.imageRouter.hasCloudflare() }
    val items by app.library.items.collectAsState()
    val images = remember(items) { items.filter { it.kind == LibraryKind.IMAGE } }
    val ver by app.settings.version.collectAsState()

    var prompt by remember { mutableStateOf("") }
    var ratio by remember { mutableStateOf("1:1") }
    var engine by remember(ver) { mutableStateOf(app.settings.imageEngine) }
    var model by remember(ver) { mutableStateOf(app.settings.imageModel) }
    var refB64 by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf("") }
    // 1.0.25 — 만든 이미지는 보관함 탭에 자동 저장하지 않고, 다운로드 카드로 먼저 보여 준다
    var lastFile by remember { mutableStateOf<GeneratedFileAttachment?>(null) }
    var lastSource by remember { mutableStateOf("나노바나나") }
    var savedToLibrary by remember { mutableStateOf(false) }
    var savedToDownloads by remember { mutableStateOf(false) }

    val pickRef = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val b64 = uriToJpegB64(context, uri, 1024)
            if (b64 != null) { refB64 = b64; statusText = "참고 이미지를 넣었어요. 이 사진을 바탕으로 편집해요." } else activity.toast("이미지를 읽지 못했어요")
        }
    }

    fun generate() {
        val p = prompt.trim()
        if (p.isEmpty()) { errorText = "이미지 프롬프트를 먼저 적어 주세요."; return }
        if (busy) return
        busy = true; errorText = ""; statusText = "이미지 생성 중… (${ImageRouting.engineLabel(engine)})"
        val refs = listOfNotNull(refB64)
        scope.launch {
            runCatching {
                val res = app.imageRouter.generate(p, ratio, model, refs, engine)
                statusText = "이미지를 저장하는 중…"
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val bytes = Base64.decode(res.imageB64, Base64.DEFAULT)
                val ext = if (res.mime.contains("jpeg") || res.mime.contains("jpg")) "jpg" else "png"
                val out = withContext(Dispatchers.IO) { DeviceTools.saveBytesToOutbox(context, "${ImageRouting.filePrefix(res.engine)}_$ts.$ext", bytes, res.mime) }
                if (!out.ok || out.attachment == null) error(out.message)
                lastFile = out.attachment
                lastSource = res.engineLabel
                savedToLibrary = false; savedToDownloads = false
                val used = "${res.engineLabel} (${res.modelUsed})"
                val note = if (res.note.isNotBlank()) " ${res.note}" else ""
                statusText = "${used}로 완성!$note 아래 다운로드 카드에서 [다운로드]·[열기]·[보관함에 저장]을 고를 수 있어요."
            }.onFailure { e ->
                if (e is CancellationException) throw e
                errorText = e.message ?: "이미지 생성에 실패했어요."
                statusText = ""
            }
            busy = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        ClaudePageHeader(
            "이미지",
            "나노바나나(Gemini) → Cloudflare FLUX → Pollinations(키 없이 무료) 순서로 자동 폴백해 이미지를 만들어요.",
            trailing = { if (images.isNotEmpty()) Badge("${images.size}개", NexusColors.Dim) },
        )
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ClaudeCard {
                Text("새 이미지 만들기", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = prompt, onValueChange = { prompt = it },
                    modifier = Modifier.fillMaxWidth(), minLines = 2, maxLines = 5,
                    placeholder = { Text("예: 안개 낀 협곡 위에 떠 있는 빛나는 도시, 일출, 시네마틱 실사 풍", fontSize = 12.5.sp) },
                    textStyle = NexusType.BodySoft.copy(color = NexusColors.Text),
                    shape = RoundedCornerShape(11.dp), colors = claudeFieldColors(),
                )
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("엔진", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                    ImageRouting.OPTIONS.forEach { o -> SlimChip(o.label, engine == o.id) { engine = o.id; app.settings.imageEngine = o.id } }
                }
                if (engine == ImageRouting.AUTO || engine == ImageRouting.NANO) {
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("모델", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                        NanoBananaApi.MODELS.forEach { m -> SlimChip(m.label, model == m.id) { model = m.id; app.settings.imageModel = m.id } }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when {
                            !hasKey && hasCfKey -> "Gemini 키 없음 → Cloudflare FLUX → Pollinations 자동 폴백"
                            !hasKey && !hasCfKey -> "Gemini·Cloudflare 키 없음 → Pollinations(키 없이 무료)로 자동 생성"
                            else -> "Gemini 한도(429)·키 없음이면 Cloudflare FLUX → Pollinations 로 자동 폴백"
                        },
                        color = NexusColors.Faint, fontSize = 11.5.sp,
                    )
                } else if (engine == ImageRouting.CLOUDFLARE && !hasCfKey) {
                    Spacer(Modifier.height(4.dp))
                    Text("Cloudflare 키가 없어 Pollinations로 대신 만들어요 · 설정에서 Account ID·API Token을 넣을 수 있어요", color = NexusColors.Faint, fontSize = 11.5.sp)
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("비율", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.padding(end = 2.dp))
                    NanoBananaApi.ASPECT_RATIOS.forEach { r -> SlimChip(r, ratio == r) { ratio = r } }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeButton(if (refB64 == null) "참고 이미지 넣기" else "참고 이미지 바꾸기", { runCatching { pickRef.launch("image/*") } }, compact = true, glyph = Glyph.LIBRARY, enabled = !busy)
                    if (refB64 != null) {
                        ClaudeButton("빼기", { refB64 = null }, compact = true, enabled = !busy)
                        Text("이 사진을 바탕으로 편집해요(나노바나나 전용)", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                    } else {
                        Text("선택 입력 · 없으면 글로 새로 만들어요", color = NexusColors.Faint, fontSize = 11.5.sp, modifier = Modifier.weight(1f))
                    }
                }
                if (refB64 != null) {
                    Spacer(Modifier.height(6.dp))
                    ImagePreviewB64(refB64!!, Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(11.dp)))
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeButton(if (busy) "그리는 중…" else "생성", { generate() }, primary = true, glyph = Glyph.SPARKLE, enabled = !busy && prompt.isNotBlank())
                    if (busy) SmallSpinner(NexusColors.Mist, 14.dp)
                    Text("${ImageRouting.optionLabel(engine)} · $ratio", color = NexusColors.Faint, fontSize = 11.5.sp)
                }
            }
            if (!hasKey) GeminiKeyGuide(go, "이미지 생성")
            if (busy || statusText.isNotBlank()) HintLine(statusText)
            if (errorText.isNotBlank()) HintLine(errorText, error = true)

            lastFile?.let { att ->
                val file = File(att.path)
                ClaudeCard(padding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlyphIcon(Glyph.PHOTO, NexusColors.Mist, size = 16.dp)
                        Spacer(Modifier.width(7.dp))
                        Text(att.name, color = NexusColors.Text, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (savedToDownloads) Badge("저장됨", NexusColors.Green)
                        else if (savedToLibrary) Badge("보관함 저장됨", NexusColors.Mist)
                        else Badge(att.typeLabel(), NexusColors.Mist)
                    }
                    Spacer(Modifier.height(8.dp))
                    if (file.isFile) ImagePreview(file, Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp)))
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ClaudeButton("다운로드", {
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) { DeviceTools.downloadOutbox(context, att) }
                                savedToDownloads = msg.startsWith("다운로드")
                                statusText = msg
                                activity.toast(msg)
                            }
                        }, primary = true, compact = true, glyph = Glyph.DOWNLOAD)
                        ClaudeButton("열기", {
                            val (ok, msg) = DeviceTools.openOutbox(context, att)
                            if (!ok) activity.toast(msg)
                        }, compact = true, glyph = Glyph.PLAY)
                        ClaudeButton("보관함에 저장", {
                            val item = app.library.addFile(file, att.name, lastSource, prompt, att.mime)
                            if (item != null) { savedToLibrary = true; activity.toast("보관함에 저장했어요") } else activity.toast("보관함에 저장하지 못했어요")
                        }, compact = true, glyph = Glyph.LIBRARY, enabled = !savedToLibrary)
                    }
                }
            }

            val recent = images.filter {
                it.source.startsWith("나노바나나") || it.source.startsWith("Cloudflare") ||
                    it.source.startsWith("Pollinations") || it.source.startsWith("Agnes")
            }.take(8)
            if (recent.isNotEmpty()) {
                ClaudeCard {
                    Text("최근 만든 이미지", color = NexusColors.Text, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.25).sp)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        recent.forEach { img ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val f = app.library.fileOf(img)
                                ImagePreview(f, Modifier.size(64.dp).clip(RoundedCornerShape(9.dp)), crop = true)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(img.name, color = NexusColors.Text, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(img.prompt.ifBlank { img.source }, color = NexusColors.Dim, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
                                    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        ClaudeButton("공유", { if (!VideoEditor.shareFile(context, f, img.mime.ifBlank { "image/png" })) activity.toast("공유할 앱이 없어요") }, compact = true, glyph = Glyph.SHARE)
                                        ClaudeButton("삭제", { app.library.delete(img.id) }, compact = true, glyph = Glyph.TRASH)
                                    }
                                }
                            }
                        }
                    }
                }
            }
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
    val bmp = remember(file.absolutePath, file.lastModified()) { VideoEditor.decodeBitmap(file, 1200) }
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
private fun ImagePreviewB64(b64: String, modifier: Modifier = Modifier) {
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
