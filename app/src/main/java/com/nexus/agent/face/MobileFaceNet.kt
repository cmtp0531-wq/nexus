package com.nexus.agent.face

import android.content.Context
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * NOX 1.0.69 — 온디바이스 딥러닝 얼굴 임베딩 (MobileFaceNet · TFLite).
 *
 * 모델: `assets/mobilefacenet.tflite` (MCarlomagno/FaceRecognitionAuth · Phla25/FaceRecognition 공개 모델, 5,233,552 bytes)
 *  - 입력 텐서: `input`  [1, 112, 112, 3] float32 RGB (python3 로 TFLite flatbuffer 직접 파싱해 확인)
 *  - 출력 텐서: `embeddings` [1, 192] float32 · 이미 L2 정규화된 임베딩 (norm ≈ 1.0 실측)
 *  - 전처리: 원작 구현과 동일하게 각 픽셀을 `(c - 128) / 128` 로 정규화 ([FaceProfileCalc.normalizeRgbForModel])
 *
 * 개인정보: 카메라 프레임·얼굴 사진 원본은 파일로 저장하지도, 네트워크로 보내지도 않는다.
 * 메모리에서 112×112 RGB 크롭 → 192개 숫자 벡터만 뽑고 원본 픽셀은 즉시 버린다.
 */
object MobileFaceNet {
    const val ASSET_NAME = "mobilefacenet.tflite"
    const val INPUT_SIZE = FaceProfileCalc.ALIGN_SIZE
    const val EMBEDDING_SIZE = FaceProfileCalc.EMBEDDING_SIZE

    @Volatile private var interpreter: Interpreter? = null
    @Volatile private var loadFailed = false

    /** 모델을 한 번만 메모리에 매핑한다. 로드에 실패하면 null (호출부는 임베딩 없이 안전하게 동작) */
    @Synchronized
    fun ensureLoaded(context: Context): Interpreter? {
        interpreter?.let { return it }
        if (loadFailed) return null
        return runCatching {
            val appContext = context.applicationContext
            val afd = appContext.assets.openFd(ASSET_NAME)
            FileInputStream(afd.fileDescriptor).use { fis ->
                val mapped: MappedByteBuffer = fis.channel.map(
                    FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength,
                )
                val options = Interpreter.Options().setNumThreads(2)
                Interpreter(mapped, options)
            }.also { interpreter = it }
        }.getOrElse {
            loadFailed = true
            null
        }
    }

    fun isAvailable(context: Context): Boolean = ensureLoaded(context) != null

    /** 양눈 정렬된 112×112 RGB 크롭에서 L2 정규화된 192차원 임베딩을 뽑는다 */
    fun embedCrop(context: Context, crop: RgbCrop?): List<Float>? {
        if (crop == null || crop.size != INPUT_SIZE || crop.pixels.size != INPUT_SIZE * INPUT_SIZE) return null
        val itp = ensureLoaded(context) ?: return null
        val input = FaceProfileCalc.normalizeRgbForModel(crop.pixels)
        if (input.size != INPUT_SIZE * INPUT_SIZE * 3) return null
        val buf = ByteBuffer.allocateDirect(input.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        buf.asFloatBuffer().put(input)
        buf.rewind()
        val out = Array(1) { FloatArray(EMBEDDING_SIZE) }
        return runCatching {
            synchronized(this) { itp.run(buf, out) }
            val norm = FaceProfileCalc.l2Normalize(out[0])
            if (FaceProfileCalc.isValidEmbedding(norm)) norm else null
        }.getOrNull()
    }

    /** 모델이 메모리에 남아 있으면 정리한다 (테스트·해제용) */
    @Synchronized
    fun close() {
        runCatching { interpreter?.close() }
        interpreter = null
        loadFailed = false
    }
}
