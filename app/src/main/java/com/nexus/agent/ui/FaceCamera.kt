package com.nexus.agent.ui

import android.content.Context
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetector
import com.nexus.agent.face.FaceFeatureExtractor
import com.nexus.agent.face.FaceSample
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 1.0.63 — 전면 카메라 미리보기 + 온디바이스 얼굴 특징 분석 세션.
 *  - 프리뷰는 PreviewView, 분석은 ImageAnalysis(ML Kit 정확 모드).
 *  - 분석 결과는 숫자 특징([FaceSample])만 콜백으로 돌려주고 영상은 저장하지 않는다.
 */
internal class FaceCameraSession(
    context: Context,
    private val lifecycleOwner: LifecycleOwner,
) {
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

    fun bind(previewView: PreviewView) {
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        val future = ProcessCameraProvider.getInstance(appContext)
        future.addListener({
            if (disposed) return@addListener
            runCatching {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val a = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setTargetResolution(Size(640, 480))
                    .build()
                a.setAnalyzer(analyzerExecutor) { proxy -> analyze(proxy) }
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, a)
                analysis = a
            }.onFailure { e ->
                emitError(e.message?.take(80) ?: "카메라를 시작하지 못했어요")
            }
        }, mainExecutor)
    }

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
        val input = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
        busy.set(true)
        detector.process(input)
            .addOnSuccessListener { faces ->
                if (disposed) return@addOnSuccessListener
                val sample = runCatching {
                    val minSide = minOf(frame.width, frame.height) * FaceFeatureExtractor.MIN_FACE_SIZE_RATIO
                    faces.filter { it.boundingBox.width() >= minSide && it.boundingBox.height() >= minSide }
                        .maxByOrNull { it.boundingBox.width().toLong() * it.boundingBox.height().toLong() }
                        ?.let { FaceFeatureExtractor.sampleFromFace(it, frame) }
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
 */
@Composable
fun FaceCameraPreview(
    modifier: Modifier = Modifier,
    onSample: (FaceSample?) -> Unit,
    onError: (String) -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnSample by rememberUpdatedState(onSample)
    val currentOnError by rememberUpdatedState(onError)
    val session = remember(lifecycleOwner) { FaceCameraSession(context, lifecycleOwner) }
    DisposableEffect(session) {
        session.onSample = { currentOnSample(it) }
        session.onError = { currentOnError(it) }
        onDispose { session.release() }
    }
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
}
