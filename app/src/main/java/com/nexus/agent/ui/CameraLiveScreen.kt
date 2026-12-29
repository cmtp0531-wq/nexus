package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalGetImage::class)
@Composable
fun CameraLiveScreen(activity: MainActivity) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var labels by remember { mutableStateOf(listOf<String>()) }
    var status by remember { mutableStateOf("카메라 권한을 확인하는 중") }
    var capturedPath by remember { mutableStateOf<String?>(null) }
    var captureUse by remember { mutableStateOf<ImageCapture?>(null) }
    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var screenActive by remember { mutableStateOf(true) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    val labeler = remember { ImageLabeling.getClient(ImageLabelerOptions.Builder().setConfidenceThreshold(0.62f).build()) }

    DisposableEffect(Unit) {
        screenActive = true
        onDispose {
            screenActive = false
            boundProvider?.unbindAll()
            labeler.close()
        }
    }

    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ClaudePageHeader(
            "라이브 카메라",
            "카메라 화면을 실시간으로 분석해요. 인식은 기기 안 ML Kit 이미지 라벨링으로 처리됩니다.",
            trailing = { Badge(if (granted) "연결됨" else "권한 필요", if (granted) NexusColors.Green else NexusColors.Amber) },
        )

        if (!granted) {
            ClaudeCard {
                Column(Modifier.fillMaxWidth().padding(vertical = 26.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(NexusColors.Panel2)
                            .border(1.dp, NexusColors.Line, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) { GlyphIcon(Glyph.CAMERA, NexusColors.Dim, size = 24.dp) }
                    Spacer(Modifier.height(12.dp))
                    Text("카메라 권한이 필요해요", color = NexusColors.Text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text("허용하면 후면 카메라 미리보기와 실시간 인식이 시작돼요.", color = NexusColors.Dim, fontSize = 12.sp)
                    Spacer(Modifier.height(14.dp))
                    ClaudeButton("카메라 권한 허용", { request.launch(Manifest.permission.CAMERA) }, primary = true, glyph = Glyph.CAMERA)
                }
            }
        } else {
            Box(
                Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(16.dp))
                    .border(1.dp, NexusColors.Line, RoundedCornerShape(16.dp))
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        val previewView = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
                        val providerFuture = ProcessCameraProvider.getInstance(ctx)
                        providerFuture.addListener({
                            if (!screenActive) return@addListener
                            val provider = providerFuture.get()
                            boundProvider = provider
                            val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                            val capture = ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                            captureUse = capture
                            val busy = AtomicBoolean(false)
                            val analysis = ImageAnalysis.Builder()
                                .setTargetResolution(Size(640, 480))
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            analysis.setAnalyzer(ContextCompat.getMainExecutor(ctx)) { proxy ->
                                val media = proxy.image
                                if (media == null || !busy.compareAndSet(false, true)) {
                                    proxy.close()
                                } else {
                                    val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                                    labeler.process(image)
                                        .addOnSuccessListener { result ->
                                            labels = result.sortedByDescending { it.confidence }.take(5).map { "${it.text} ${(it.confidence * 100).toInt()}%" }
                                            status = if (labels.isEmpty()) "뚜렷한 대상을 찾지 못했어요" else "실시간 인식 중"
                                        }
                                        .addOnFailureListener { status = "이미지 분석 오류" }
                                        .addOnCompleteListener { busy.set(false); proxy.close() }
                                }
                            }
                            try {
                                provider.unbindAll()
                                provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
                                status = "후면 카메라 연결됨"
                            } catch (e: Exception) {
                                status = "카메라를 시작하지 못했어요: ${e.localizedMessage ?: "알 수 없는 오류"}"
                            }
                        }, ContextCompat.getMainExecutor(ctx))
                        previewView
                    },
                    update = {},
                )
            }

            ClaudeCard(padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(8.dp).clip(CircleShape)
                            .background(if (labels.isEmpty()) NexusColors.Amber else NexusColors.Green)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(status, color = NexusColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                if (labels.isEmpty()) {
                    Text("인식 결과가 여기에 표시돼요.", color = NexusColors.Dim, fontSize = 12.sp)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        labels.forEach { l -> Badge(l, NexusColors.Cyan) }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ClaudeButton(
                    "인식 결과 질문",
                    onClick = {
                        if (labels.isNotEmpty()) {
                            activity.app.agent.submit("카메라 라이브 인식 결과를 바탕으로 설명해 줘: ${labels.joinToString(", ")}")
                            status = "인식된 항목을 NOX 비서에 전달했어요"
                        } else status = "먼저 인식 결과를 기다려 주세요"
                    },
                    modifier = Modifier.weight(1f),
                    enabled = labels.isNotEmpty(),
                    primary = true,
                )
                ClaudeButton(
                    "사진 촬영",
                    onClick = {
                        val capture = captureUse
                        if (capture == null) status = "카메라 준비 중이에요"
                        else {
                            val captureDir = File(activity.filesDir, "nexus_artifacts/captures").apply { mkdirs() }
                            val file = File(captureDir, "nexus_capture_${System.currentTimeMillis()}.jpg")
                            val options = ImageCapture.OutputFileOptions.Builder(file).build()
                            capture.takePicture(options, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                                    capturedPath = file.absolutePath
                                    status = "사진 저장 완료"
                                }
                                override fun onError(exception: ImageCaptureException) {
                                    status = "촬영 실패: ${exception.message}"
                                }
                            })
                        }
                    },
                    modifier = Modifier.weight(1f),
                    primary = false,
                )
            }
            capturedPath?.let { Text("최근 촬영: ${File(it).name} · 앱 내부 임시 저장", color = NexusColors.Faint, fontSize = 11.sp) }
        }
    }
}
