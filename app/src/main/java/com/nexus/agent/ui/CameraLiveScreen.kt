package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
        Text("라이브 카메라", color = NexusColors.Text, fontSize = 24.sp)
        Text("카메라 화면을 실시간으로 분석합니다. 인식은 기기 내 ML Kit 이미지 라벨링으로 처리됩니다.", color = NexusColors.Dim, fontSize = 12.sp)
        if (!granted) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Button(onClick = { request.launch(Manifest.permission.CAMERA) }) { Text("카메라 권한 허용") }
            }
        } else {
            AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f).border(1.dp, NexusColors.Line, RoundedCornerShape(22.dp)),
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
                                        status = if (labels.isEmpty()) "뚜렷한 대상을 찾지 못했습니다" else "실시간 인식 중"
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
                            status = "카메라를 시작하지 못했습니다: ${e.localizedMessage ?: "알 수 없는 오류"}"
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                },
                update = {}
            )
            Column(Modifier.fillMaxWidth().background(NexusColors.Panel, RoundedCornerShape(18.dp)).padding(14.dp)) {
                Text(status, color = NexusColors.Text, fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
                Text(if (labels.isEmpty()) "인식 결과가 여기에 표시됩니다." else labels.joinToString("  ·  "), color = NexusColors.Cyan, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(
                    onClick = {
                        if (labels.isNotEmpty()) {
                            activity.app.agent.submit("카메라 라이브 인식 결과를 바탕으로 설명해 줘: ${labels.joinToString(", ")}")
                            status = "인식된 항목을 NEXUS 비서에 전달했습니다"
                        } else status = "먼저 인식 결과를 기다려 주세요"
                    },
                    modifier = Modifier.weight(1f),
                    enabled = labels.isNotEmpty()
                ) { Text("인식 결과 질문") }
                Button(
                    onClick = {
                        val capture = captureUse
                        if (capture == null) status = "카메라 준비 중입니다"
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
                    modifier = Modifier.weight(1f)
                ) { Text("사진 촬영") }
            }
            capturedPath?.let { Text("최근 촬영: ${File(it).name} · 앱 내부 임시 저장", color = NexusColors.Dim, fontSize = 11.sp) }
        }
    }
}
