package com.nexus.agent.ui

import android.content.Context
import android.os.SystemClock
import android.util.Size
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetector
import com.nexus.agent.face.FaceFeatureExtractor
import com.nexus.agent.face.FaceSample
import com.nexus.agent.face.faceCameraBinding
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 1.0.63 — 전면 카메라 미리보기 + 온디바이스 얼굴 특징 분석 세션.
 * 1.0.64 — showPreview=false(잠금 화면)면 PreviewView·Preview 유스케이스를 아예 만들지 않고
 *          ImageAnalysis만 조용히 바인딩해 화면에 카메라 영상이 전혀 보이지 않는다.
 * 1.0.69 — YUV 프레임을 RGB 로 바꿔 양눈 정렬 112×112 크롭 → MobileFaceNet 임베딩까지 [FaceSample] 에 담는다.
 *  - 분석 결과는 숫자 특징([FaceSample])만 콜백으로 돌려주고 영상은 저장하지 않는다.
 */
internal class FaceCameraSession(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
    showPreview: Boolean = true,
) {
    private val binding = faceCameraBinding(showPreview)
    private val appContext = context.applicationContext
    private val mainExecutor = ContextCompat.getMainExecutor(appContext)
    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private val detector: FaceDetector = FaceFeatureExtractor.detector()
    private val busy = AtomicBoolean(false)
    private var lastAcceptedAt = 0L
    private var disposed = false
    private var provider: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null

    @Volatile var onSample: (FaceSample?) -> Unit = {}
    @Volatile var onError: (String) -> Unit = {}

    /** 분석 스레드·ML Kit 콜백 어디서든 항상 메인 스레드로 결과를 넘긴다 */
    private fun emit(sample: FaceSample?) {
        mainExecutor.execute { runCatching { onSample(sample) } }
    }

    private fun emitError(message: String) {
        mainExecutor.execute { runCatching { onError(message) } }
    }

    fun bind(previewView: PreviewView? = null) {
        val pv = previewView?.takeIf { binding.usePreview }
        pv?.scaleType = PreviewView.ScaleType.FILL_CENTER
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            if (disposed) return@addListener
            runCatching {
                val p = future.get()
                provider = p
                val useCases = mutableListOf<androidx.camera.core.UseCase>()
                if (pv != null) {
                    // 학습 화면: 기존처럼 프리뷰 + 분석
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                    useCases += preview
                }
                // 잠금 화면(showPreview=false)은 ImageAnalysis만 — 카메라 프리뷰를 화면에 노출하지 않는다
                val a = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetResolution(Size(640, 480))
                    .build()
                a.setAnalyzer(analyzerExecutor) { proxy -> analyze(proxy) }
                useCases += a
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, *useCases.toTypedArray())
                analysis = a
            }.onFailure { e ->
                emitError(e.message?.take(80) ?: "카메라를 시작하지 못했어요")
            }
        }, mainExecutor)
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyze(proxy: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        if (disposed || busy.get() || now - lastAcceptedAt < MIN_ANALYSIS_INTERVAL_MS) {
            proxy.close()
            return
        }
        lastAcceptedAt = now
        val media = proxy.image
        if (media == null) {
            proxy.close()
            emit(null)
            return
        }
        val frame = runCatching { FaceFeatureExtractor.lumaFromProxy(proxy) }.getOrNull()
        if (frame == null) {
            proxy.close()
            emit(null)
            return
        }
        // 1.0.69 — MobileFaceNet 임베딩용 RGB 프레임(회전 보정 · 메모리 전용). proxy 가 닫히기 전에 분석 스레드에서 만든다
        val rgbFrame = runCatching { FaceFeatureExtractor.rgbFromProxy(proxy) }.getOrNull()
        val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        busy.set(true)
        detector.process(input)
            .addOnSuccessListener { faces ->
                if (disposed) return@addOnSuccessListener
                val sample = runCatching {
                    val minSide = minOf(frame.width, frame.height) * FaceFeatureExtractor.MIN_FACE_SIZE_RATIO
                    faces.filter { it.boundingBox.width() >= minSide && it.boundingBox.height() >= minSide }
                        .maxByOrNull { it.boundingBox.width().toLong() * it.boundingBox.height().toLong() }
                        ?.let { FaceFeatureExtractor.sampleFromFace(it, frame, rgbFrame, appContext) }
                }.getOrNull()
                emit(sample)
            }
            .addOnFailureListener { if (!disposed) emit(null) }
            .addOnCompleteListener {
                busy.set(false)
                runCatching { proxy.close() }
            }
    }

    fun release() {
        disposed = true
        runCatching { analysis?.clearAnalyzer() }
        runCatching { provider?.unbindAll() }
        runCatching { detector.close() }
        runCatching { analyzerExecutor.shutdown() }
    }

    companion object {
        /** 분석 주기 (~9fps) — 잠금 해제 반응과 발열·배터리 사이 균형 */
        const val MIN_ANALYSIS_INTERVAL_MS = 110L
    }
}

/**
 * 전면 카메라 미리보기 + 얼굴 특징 콜백. 권한은 호출하는 화면에서 확인·요청한다.
 * [onSample] 은 얼굴이 잡히면 숫자 특징을, 얼굴이 없거나 품질이 낮으면 null 을 받는다.
 * [showPreview] 가 false 이면 PreviewView를 만들지 않고(레이아웃 크기 0.dp) ImageAnalysis만 조용히 돌린다.
 */
@Composable
fun FaceCameraPreview(
    modifier: Modifier = Modifier,
    showPreview: Boolean = true,
    onSample: (FaceSample?) -> Unit,
    onError: (String) -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnSample by rememberUpdatedState(onSample)
    val currentOnError by rememberUpdatedState(onError)
    val binding = remember(showPreview) { faceCameraBinding(showPreview) }
    val session = remember(lifecycleOwner, showPreview) { FaceCameraSession(context, lifecycleOwner, showPreview) }
    DisposableEffect(session) {
        session.onSample = { currentOnSample(it) }
        session.onError = { currentOnError(it) }
        onDispose { session.release() }
    }
    if (binding.usePreview) {
        AndroidView(
            modifier = modifier,
            factory = { ctx ->
                PreviewView(ctx).also { pv ->
                    session.onSample = { currentOnSample(it) }
                    session.onError = { currentOnError(it) }
                    session.bind(pv)
                }
            },
        )
    } else {
        // 1.0.64 — 카메라 프리뷰 숨김: PreviewView 미생성 · 화면 크기 0 · ImageAnalysis 전용 바인딩
        LaunchedEffect(session) {
            session.onSample = { currentOnSample(it) }
            session.onError = { currentOnError(it) }
            session.bind(null)
        }
        Box(Modifier.size(0.dp))
    }
}
