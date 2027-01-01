package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.util.Base64
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nexus.agent.agent.InlineCommandParser
import com.nexus.agent.agent.Role
import com.nexus.agent.voice.LiveSpeech
import com.nexus.agent.voice.VoiceSpeakerGate
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * 1.0.22 — 피클 전화 스타일 전체 화면 라이브 음성 통화.
 * 1.0.24 — Gemini Live 식 전화 + 카메라 통합:
 *  - 카메라 OFF: 화면 정중앙에 큰 EmoCharacter (EMO 눈 두 개 · 44종 감정 · 모핑 · 깜빡임 · speechLevel 반응)
 *  - 카메라 ON: 실시간 카메라 프리뷰(기본 후면 — 책·문제집·화면 비추기) 위에 상단 상태·작은 EMO 눈 배지,
 *    하단 자막 1~2줄·컨트롤이 겹쳐 보인다. 말할 때마다 최신 고해상도 프레임(최대 1440px JPEG)을 비전 모델에 함께 보낸다.
 *  - 하단: 음소거 · 카메라 · (카메라 ON 일 때) 카메라 전환 · 빨간 통화 종료
 */
@Composable
fun LiveCallScreen(activity: MainActivity, onClose: () -> Unit) {
    val app = activity.app
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val state by app.agent.state.collectAsState()
    val chat by app.agent.chat.collectAsState()
    val listening by activity.listening
    val partial by activity.partial
    val level by activity.level
    val speaking by app.speaker.speaking.collectAsState()
    // 1.0.80 — 음성-대본 실시간 동기화: 실제 TTS 소리가 나온 만큼(spokenChars/totalSpeechChars)만 타자 치듯 보여 준다
    val speechStartedAt by app.speaker.speechStartedAt.collectAsState()
    val spokenChars by app.speaker.spokenChars.collectAsState()
    val speechTotalChars by app.speaker.speechTotalChars.collectAsState()
    // 1.0.31 — ElevenLabs 호출이 실패해 기기 기본 TTS 로 폴백되면 통화 화면 상태 줄에 원인을 바로 보여 준다
    val speakerError by app.speaker.lastError.collectAsState()
    val muted by activity.callMuted
    val notice by activity.callNotice
    // 1.0.65 — "내 목소리만 듣기" 필터 상태 표시
    val settingsVer by app.settings.version.collectAsState()
    val voiceProfile by app.voiceProfile.profile.collectAsState()
    val filterLabel = remember(settingsVer, voiceProfile) {
        VoiceSpeakerGate.statusLabel(app.settings.voiceOnlyFilterEnabled, voiceProfile != null)
    }
    var cameraOn by remember { mutableStateOf(false) }
    var lensFacing by remember { mutableIntStateOf(CameraSelector.LENS_FACING_BACK) }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var pendingCamera by remember { mutableStateOf(false) }
    var cameraNotice by remember { mutableStateOf("") }
    var frameReady by remember { mutableStateOf(false) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var seconds by remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        while (true) { delay(1000); seconds++ }
    }
    BackHandler { onClose() }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraGranted = granted
        if (granted) {
            if (pendingCamera) cameraOn = true
        } else {
            cameraNotice = "카메라 권한이 필요해요"
            cameraOn = false
        }
        pendingCamera = false
    }

    fun toggleCamera() {
        cameraNotice = ""
        if (cameraOn) { cameraOn = false; return }
        if (cameraGranted) cameraOn = true
        else { pendingCamera = true; cameraPermission.launch(Manifest.permission.CAMERA) }
    }

    // 카메라가 켜져 있는 동안만 통화 프레임을 MainActivity 에 올려 둔다 (말할 때 최신 프레임을 함께 보냄)
    DisposableEffect(cameraOn) {
        activity.callCameraOn.value = cameraOn
        if (!cameraOn) { activity.callFrameJpegB64 = null; previewView = null }
        onDispose {
            activity.callCameraOn.value = false
            activity.callFrameJpegB64 = null
        }
    }

    // 카메라 프리뷰 + 고해상도 프레임 분석을 한 번에 바인딩 (전·후면 전환 시 다시 바인딩)
    DisposableEffect(cameraOn, lensFacing, cameraGranted, previewView) {
        val pv = previewView
        if (!cameraOn || !cameraGranted || pv == null) {
            frameReady = false
            onDispose { }
        } else {
            frameReady = false
            val future = ProcessCameraProvider.getInstance(context)
            var provider: ProcessCameraProvider? = null
            var analysis: ImageAnalysis? = null
            var executor: ExecutorService? = null
            var disposed = false
            var lastFrameAt = 0L
            future.addListener({
                if (disposed) return@addListener
                try {
                    val p = future.get()
                    provider = p
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                    val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                    val ex = Executors.newSingleThreadExecutor()
                    executor = ex
                    val an = ImageAnalysis.Builder()
                        .setTargetResolution(Size(1440, 1080))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis = an
                    an.setAnalyzer(ex) { proxy ->
                        try {
                            val now = System.currentTimeMillis()
                            if (now - lastFrameAt >= 350L) {
                                lastFrameAt = now
                                val b64 = frameJpegBase64(proxy, maxSide = 1440)
                                if (b64 != null) {
                                    activity.callFrameJpegB64 = b64
                                    pv.post { if (!disposed) frameReady = true }
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            proxy.close()
                        }
                    }
                    val selector = if (lensFacing == CameraSelector.LENS_FACING_FRONT) CameraSelector.DEFAULT_FRONT_CAMERA
                    else CameraSelector.DEFAULT_BACK_CAMERA
                    p.unbindAll()
                    p.bindToLifecycle(lifecycleOwner, selector, preview, capture, an)
                    cameraNotice = ""
                } catch (e: Exception) {
                    cameraNotice = "카메라를 시작하지 못했어요: ${e.localizedMessage ?: "알 수 없는 오류"}"
                    cameraOn = false
                }
            }, ContextCompat.getMainExecutor(context))
            onDispose {
                disposed = true
                frameReady = false
                activity.callFrameJpegB64 = null
                runCatching { analysis?.clearAnalyzer() }
                runCatching { provider?.unbindAll() }
                runCatching { executor?.shutdown() }
            }
        }
    }

    val pulse by rememberInfiniteTransition(label = "speech").animateFloat(
        0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "pulse",
    )
    val speechLevel = if (speaking) 0.45f + 0.55f * abs(sin(pulse * 6.2832f)) else 0f

    val mood = when {
        listening -> Mood.LISTENING
        state.running -> state.stageMood ?: Mood.THINKING
        // 1.0.74 — 말하는 중에는 그 답변의 맥락 표정(집중 찌푸림·놀람·사과·궁금·기본 등)을 보여 준다
        speaking -> state.responseMood ?: Mood.SPEAKING
        else -> Mood.IDLE
    }
    val statusLabel = when {
        muted -> "연결됨 · 음소거"
        listening -> "연결됨 · 듣는 중"
        state.running -> "연결됨 · 생각 중"
        speaking -> "연결됨 · 말하는 중"
        else -> "연결됨"
    }
    // 1.0.80 — 다 회색 계열(모노크롬): 파란색·시안색 없이 그레이/차콜만 쓴다
    val dotColor = when {
        muted -> CallTextDim
        listening -> CallText
        state.running -> CallTextDim
        speaking -> CallText
        else -> CallGlow
    }
    // 1.0.80 — 통화 대본은 실제 TTS 소리가 시작된 시점부터 말한 만큼 한 글자씩 타자 치듯 드러난다
    //          (소리 시작 전에는 대본을 먼저 툭 띄우지 않는다. 음성이 꺼져 있을 때만 즉시 전체 표시)
    val fullAnswerRaw = if (state.running && state.streamText.isNotBlank()) state.streamText
        else chat.lastOrNull { it.role == Role.NEXUS }?.text.orEmpty()
    val fullAnswer = remember(fullAnswerRaw) { InlineCommandParser.stripTags(fullAnswerRaw) }
    val voiceSyncOn = remember(settingsVer) { app.settings.voiceFeedback != "off" }
    val syncedAnswer = when {
        !speaking -> fullAnswer
        !voiceSyncOn -> fullAnswer
        speechStartedAt <= 0L || speechTotalChars <= 0 -> ""
        spokenChars >= speechTotalChars -> fullAnswer
        else -> LiveSpeech.visibleBySpoken(fullAnswer, spokenChars, speechTotalChars)
    }
    val subtitle = when {
        listening -> partial.ifBlank { "듣고 있어요…" }
        state.running && !speaking -> state.thought.ifBlank { state.status }.ifBlank { "생각 중…" }
        speaking -> syncedAnswer.ifBlank { "말하는 중…" }
        notice.isNotBlank() -> notice
        muted -> "마이크가 꺼져 있어요"
        cameraOn -> "비추고 있는 것을 말로 물어보세요"
        else -> fullAnswer.ifBlank { "말을 걸어 보세요" }
    }
    val transcriptScroll = rememberScrollState()
    // 타자 칠 때 자동 하단 스크롤
    LaunchedEffect(subtitle) {
        delay(24)
        runCatching { transcriptScroll.scrollTo(transcriptScroll.maxValue) }
    }
    val cameraActive = cameraOn && cameraGranted

    Box(Modifier.fillMaxSize().background(if (cameraActive) Color.Black else CallBg)) {
        if (cameraActive) {
            // 실시간 카메라 프리뷰가 화면 전체(사이드바·시스템 바까지)를 꿉 채운다 — 비추는 대상(책·문제집·화면)이 또렷하게 보이게
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        setBackgroundColor(android.graphics.Color.BLACK)
                        layoutParams = android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                        previewView = this
                    }
                },
                update = {},
            )
            // 위·아래만 살짝 어둡게 (자막·컨트롤 가독성)
            Box(
                Modifier.fillMaxSize().drawBehind {
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.58f),
                            0.20f to Color.Transparent,
                            0.66f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.80f),
                        )
                    )
                }
            )
        } else {
            // 얼굴 뒤로 은은하게 퍼지는 회색 빛 (테두리 없이 부드러운 원형 그라데이션만 · 파란색 없음)
            Box(
                Modifier.fillMaxSize().drawBehind {
                    drawRect(
                        Brush.radialGradient(
                            listOf(CallGlow.copy(alpha = 0.14f), CallGlowSoft.copy(alpha = 0.04f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.42f),
                            radius = size.minDimension * 0.62f,
                        )
                    )
                }
            )
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp)) {
            if (cameraActive) {
                // 상단: 통화 상태 · 타이머 · 작은 EMO 눈 배지
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                            Text(statusLabel, color = Color.White.copy(alpha = 0.92f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
                            Text(formatCallTime(seconds), color = Color.White.copy(alpha = 0.72f), fontSize = 13.5.sp, fontWeight = FontWeight.Light)
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            (if (lensFacing == CameraSelector.LENS_FACING_FRONT) "전면 카메라" else "후면 카메라") +
                                " · " + (if (frameReady) "화면을 읽을 준비됨" else "화면 준비 중…") +
                                (if (filterLabel.isNotBlank()) " · $filterLabel" else ""),
                            color = Color.White.copy(alpha = 0.66f), fontSize = 11.sp,
                        )
                    }
                    Box(
                        Modifier.size(58.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = 0.34f)).padding(5.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        EmoCharacter(
                            mood = mood, speechLevel = speechLevel, listening = listening, level = level,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
            } else {
                // 1.0.80 — 카메라 OFF 기본 화면: 위쪽에는 EMO 얼굴만 깔끔하게 (상태 문구·타이머·필터 라벨 제거)
                Spacer(Modifier.height(24.dp))
                Box(
                    Modifier.weight(1f).fillMaxWidth()
                        // 1.0.112 — 말하는 중 얼굴을 한 번 탭하면 즉시 끼어들어 발화를 멈추고 듣는다
                        .then(if (speaking) Modifier.bouncyClick { activity.interruptSpeakingAndListen() } else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    EmoCharacter(
                        mood = mood,
                        speechLevel = speechLevel,
                        listening = listening,
                        level = level,
                        cameraLook = null,
                        modifier = Modifier.fillMaxWidth(0.82f).aspectRatio(1f),
                    )
                }
            }

            // 1.0.80 — 하단 대본: 반투명 회색 라운드 박스 + 스크롤 (maxLines 제한 제거 → 긴 대본도 절대 안 잘린다)
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                    .background(if (cameraActive) Color.Black.copy(alpha = 0.46f) else CallBoxBg)
                    .border(1.dp, if (cameraActive) Color.White.copy(alpha = 0.12f) else CallBoxBorder, RoundedCornerShape(20.dp))
                    // 1.0.112 — 말하는 중 대본을 한 번 탭하면 즉시 발화를 멈추고 듣기로 전환한다 (지연 0ms)
                    .then(if (speaking) Modifier.bouncyClick { activity.interruptSpeakingAndListen() } else Modifier)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    subtitle,
                    color = if (cameraActive || listening) CallText else CallText.copy(alpha = 0.92f),
                    fontSize = 15.5.sp,
                    lineHeight = 23.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 64.dp, max = 180.dp)
                        .verticalScroll(transcriptScroll),
                )
            }
            if (speakerError.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    speakerError,
                    color = CallTextDim,
                    fontSize = 11.5.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (cameraNotice.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(cameraNotice, color = CallTextDim, fontSize = 11.5.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(18.dp))

            // 피클 전화 스타일 하단 컨트롤 (+ 카메라가 켜지면 전·후면 전환 버튼)
            Row(
                Modifier.fillMaxWidth().padding(bottom = 26.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CallControl(
                    glyph = if (muted) Glyph.MIC_OFF else Glyph.MIC,
                    label = if (muted) "음소거됨" else "음소거",
                    active = muted,
                    onClick = { activity.toggleCallMute() },
                )
                CallControl(
                    glyph = if (cameraOn) Glyph.CAMERA_OFF else Glyph.CAMERA,
                    label = if (cameraOn) "카메라 끄기" else "카메라",
                    active = cameraOn,
                    onClick = { toggleCamera() },
                )
                if (cameraOn) {
                    CallControl(
                        glyph = Glyph.REFRESH,
                        label = "카메라 전환",
                        active = false,
                        onClick = {
                            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT
                            else CameraSelector.LENS_FACING_BACK
                            cameraNotice = ""
                        },
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(66.dp).clip(CircleShape).background(CallSurfaceHi).bouncyClick { onClose() },
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.PHONE, CallText, size = 27.dp, modifier = Modifier.rotate(135f)) }
                    Spacer(Modifier.height(8.dp))
                    Text("통화 종료", color = if (cameraActive) Color.White.copy(alpha = 0.78f) else CallTextDim, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun CallControl(glyph: Glyph, label: String, active: Boolean, onClick: () -> Unit) {
    // 1.0.80 — 다 회색 계열(모노크롬): 활성 #3F3F46 · 비활성 #27272A · 글리프 #F4F4F5
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(60.dp).clip(CircleShape)
                .background(if (active) CallSurfaceHi else CallSurface)
                .bouncyClick(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) { GlyphIcon(glyph, CallText, size = 24.dp) }
        Spacer(Modifier.height(8.dp))
        Text(label, color = CallTextDim, fontSize = 12.sp)
    }
}

// 1.0.80 — 통화 화면 전용 모노크롬 그레이 팔레트 (파란색·시안색 제거)
private val CallBg = Color(0xFF121214)
private val CallSurface = Color(0xFF27272A)
private val CallSurfaceHi = Color(0xFF3F3F46)
private val CallGlow = Color(0xFF71717A)
private val CallGlowSoft = Color(0xFFA1A1AA)
private val CallText = Color(0xFFF4F4F5)
private val CallTextDim = Color(0xFFA1A1AA)
private val CallBoxBg = Color(0xFF27272A).copy(alpha = 0.72f)
private val CallBoxBorder = Color.White.copy(alpha = 0.10f)

/**
 * 1.0.24 — ImageAnalysis(YUV_420_888) 프레임을 회전하고 최대 [maxSide]px 로 줄여
 * 글자가 선명히 읽히는 JPEG(Base64)로 만든다. 실패하면 null.
 */
private fun frameJpegBase64(proxy: ImageProxy, maxSide: Int): String? {
    val w = proxy.width
    val h = proxy.height
    if (w <= 0 || h <= 0) return null
    val ySize = w * h
    val nv21 = ByteArray(ySize * 3 / 2)
    val yPlane = proxy.planes[0]
    val uPlane = proxy.planes[1]
    val vPlane = proxy.planes[2]
    var pos = 0
    val yBuf = yPlane.buffer
    for (row in 0 until h) {
        yBuf.position(row * yPlane.rowStride)
        yBuf.get(nv21, pos, w)
        pos += w
    }
    val uBuf = uPlane.buffer
    val vBuf = vPlane.buffer
    val cw = w / 2
    val ch = h / 2
    for (row in 0 until ch) {
        val rowV = row * vPlane.rowStride
        val rowU = row * uPlane.rowStride
        for (col in 0 until cw) {
            nv21[pos++] = vBuf.get(rowV + col * vPlane.pixelStride)
            nv21[pos++] = uBuf.get(rowU + col * uPlane.pixelStride)
        }
    }
    val yuv = YuvImage(nv21, ImageFormat.NV21, w, h, null)
    val rawOut = ByteArrayOutputStream()
    if (!yuv.compressToJpeg(Rect(0, 0, w, h), 88, rawOut)) return null
    var bmp = BitmapFactory.decodeByteArray(rawOut.toByteArray(), 0, rawOut.size()) ?: return null
    val rot = proxy.imageInfo.rotationDegrees
    if (rot != 0) {
        val m = Matrix().apply { postRotate(rot.toFloat()) }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (rotated !== bmp) bmp.recycle()
        bmp = rotated
    }
    val longest = max(bmp.width, bmp.height)
    if (longest > maxSide) {
        val scale = maxSide.toFloat() / longest
        val nw = (bmp.width * scale).toInt().coerceAtLeast(1)
        val nh = (bmp.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
        if (scaled !== bmp) bmp.recycle()
        bmp = scaled
    }
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 88, out)
    bmp.recycle()
    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
}

/** 초를 `00:12` 형식으로 */
fun formatCallTime(totalSeconds: Long): String {
    val s = totalSeconds.coerceAtLeast(0)
    return "%02d:%02d".format(s / 60, s % 60)
}
