package com.nexus.agent.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Front-camera face tracking. Frames are processed on-device by ML Kit; no image is
 * stored, uploaded, or sent to the AI provider. Returns a normalized gaze target.
 */
@Composable
fun rememberFaceGazeTarget(): Offset? {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissionGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var gaze by remember { mutableStateOf<Offset?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionGranted = granted
        if (!granted) gaze = null
    }

    LaunchedEffect(Unit) {
        if (!permissionGranted) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    DisposableEffect(permissionGranted, lifecycleOwner) {
        if (!permissionGranted) {
            gaze = null
            onDispose { }
        } else {
            val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
            val executor = Executors.newSingleThreadExecutor()
            val detectorOptions = FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_NONE)
                .enableTracking()
                .build()
            val detector = FaceDetection.getClient(detectorOptions)
            var disposed = false
            var provider: ProcessCameraProvider? = null
            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(executor) { proxy ->
                analyzeFace(proxy, detector) { target ->
                    if (!disposed) gaze = target
                }
            }
            cameraProviderFuture.addListener({
                if (disposed) return@addListener
                try {
                    provider = cameraProviderFuture.get()
                    provider?.unbindAll()
                    provider?.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_FRONT_CAMERA,
                        analysis,
                    )
                } catch (_: Exception) {
                    gaze = null
                }
            }, ContextCompat.getMainExecutor(context))
            onDispose {
                disposed = true
                provider?.unbind(analysis)
                analysis.clearAnalyzer()
                detector.close()
                executor.shutdown()
                gaze = null
            }
        }
    }
    return gaze
}

@OptIn(ExperimentalGetImage::class)
private fun analyzeFace(
    proxy: ImageProxy,
    detector: com.google.mlkit.vision.face.FaceDetector,
    onResult: (Offset?) -> Unit,
) {
    val mediaImage = proxy.image
    if (mediaImage == null) {
        proxy.close()
        onResult(null)
        return
    }
    val rotation = proxy.imageInfo.rotationDegrees
    val input = InputImage.fromMediaImage(mediaImage, rotation)
    detector.process(input)
        .addOnSuccessListener { faces ->
            val face = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
            if (face == null) {
                onResult(null)
            } else {
                val orientedWidth = if (rotation == 90 || rotation == 270) proxy.height.toFloat() else proxy.width.toFloat()
                val orientedHeight = if (rotation == 90 || rotation == 270) proxy.width.toFloat() else proxy.height.toFloat()
                val center = face.boundingBox.centerX().toFloat() to face.boundingBox.centerY().toFloat()
                val x = (((center.first / max(1f, orientedWidth)) - 0.5f) * 2f * 1.15f).coerceIn(-0.82f, 0.82f)
                val y = (((center.second / max(1f, orientedHeight)) - 0.5f) * 2f * 0.90f).coerceIn(-0.62f, 0.62f)
                onResult(Offset(x, y))
            }
        }
        .addOnFailureListener { onResult(null) }
        .addOnCompleteListener { proxy.close() }
}
