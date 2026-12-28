package com.nexus.agent.voice

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.GeneratedAudio
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.nexus.agent.NexusApp
import com.nexus.agent.data.OfflineTtsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 1.0.42 — 다운로드형 오프라인 한국어 신경망 TTS (Sherpa-ONNX + Supertonic-3 다중 화자).
 *
 *  - [OfflineTtsStore] 가 `filesDir/offline_tts/supertonic-3/` 에 내려받아 둔 int8 모델 7파일을 읽는다
 *  - `GenerationConfig(sid = 화자 0~9, speed = 말하기 속도, numSteps = 4, extra = {"lang": "ko"})`
 *  - 1.0.88 — 추론 속도 2배: `NUM_STEPS` 8 → **4**, `numThreads` 2 → **4**(CPU 2~4개 자동 · [threadCount])로 높였다.
 *    합성 결과(float 샘플 [-1,1])는 16-bit PCM([toPcm16])으로 바로 바꿔 [Speaker] 가 AudioTrack 으로 메모리에서 직접 재생한다
 *    (WAV 파일 디스크 쓰기 · MediaPlayer 거치지 않음).
 *  - 인터넷·API 키 없이 100% 기기 안에서만 돈다
 */
class OfflineNeuralTts(private val app: NexusApp) {

    private var tts: OfflineTts? = null
    private var loadedDir: String = ""
    private val mutex = Mutex()

    /** 지금 쓸 수 있는 상태인지 (설정 켜짐 + 모델 7파일 설치) */
    fun isReady(): Boolean = app.settings.offlineNeuralTts && app.offlineTts.isInstalled()

    /** 엔진 생성 (모델 폴더가 바뀌었거나 지워졌으면 다시 만든다) */
    @Synchronized
    private fun engine(): OfflineTts? {
        val dir = app.offlineTts.dir
        if (!OfflineTtsStore.hasRequiredFiles(dir)) {
            releaseLocked()
            return null
        }
        val existing = tts
        if (existing != null && loadedDir == dir.absolutePath) return existing
        releaseLocked()
        return runCatching {
            val cfg = buildConfig(dir)
            OfflineTts(assetManager = null, config = cfg).also {
                tts = it
                loadedDir = dir.absolutePath
            }
        }.getOrNull()
    }

    @Synchronized
    private fun releaseLocked() {
        runCatching { tts?.release() }
        tts = null
        loadedDir = ""
    }

    fun release() = releaseLocked()

    /**
     * 1.0.44 — 경량 warm-up 훅: 최초 1회 ONNX 세션을 미리 로드해 둔다 (UI 렉 없게 Dispatchers.IO).
     * 모델 7파일이 없거나 로드에 실패하면 false.
     */
    suspend fun ensureLoaded(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock { engine() != null }
    }

    /**
     * 문장 하나를 합성한다. 실패하면 null.
     * [speakerId] 0~4 = 여성 F1~F5, 5~9 = 남성 M1~M5. [speed] 는 말하기 속도(0.5~2.0).
     */
    suspend fun synthesize(text: String, speakerId: Int, speed: Float): GeneratedAudio? = withContext(Dispatchers.Default) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext null
        mutex.withLock {
            val engine = engine() ?: return@withLock null
            runCatching {
                val sid = speakerId.coerceIn(0, OfflineTtsStore.SPEAKER_COUNT - 1)
                val cfg = GenerationConfig(
                    speed = speed.coerceIn(0.5f, 2.0f),
                    sid = sid,
                    numSteps = NUM_STEPS,
                    extra = mapOf("lang" to LANG_KO),
                )
                engine.generateWithConfig(clean, cfg)?.takeIf { it.samples.isNotEmpty() }
            }.getOrNull()
        }
    }

    companion object {
        /** 1.0.88 — 추론 스텝 8 → 4 (Supertonic-3 속도 약 2배 · 4스텝도 자연스러운 품질) */
        const val NUM_STEPS = 4
        /** 1.0.88 — ONNX 런타임 스레드 상한 (CPU 2~4개 안에서 자동) */
        const val MAX_THREADS = 4
        const val LANG_KO = "ko"
        const val WAV_HEADER_SIZE = 44

        /** 1.0.88 — CPU 개수에 맞춘 추론 스레드 수: 최소 2 · 최대 4 ([MAX_THREADS]) — 순수 Kotlin 단위 테스트 대상 */
        fun threadCount(processors: Int = Runtime.getRuntime().availableProcessors()): Int =
            processors.coerceIn(2, MAX_THREADS)

        /** Sherpa-ONNX Supertonic-3 OfflineTts 설정 (모델 7파일의 절대 경로 · 1.0.88 numThreads 4) */
        fun buildConfig(dir: File, threads: Int = threadCount()): OfflineTtsConfig {
            val sup = OfflineTtsSupertonicModelConfig(
                durationPredictor = File(dir, "duration_predictor.int8.onnx").absolutePath,
                textEncoder = File(dir, "text_encoder.int8.onnx").absolutePath,
                vectorEstimator = File(dir, "vector_estimator.int8.onnx").absolutePath,
                vocoder = File(dir, "vocoder.int8.onnx").absolutePath,
                ttsJson = File(dir, "tts.json").absolutePath,
                unicodeIndexer = File(dir, "unicode_indexer.bin").absolutePath,
                voiceStyle = File(dir, "voice.bin").absolutePath,
            )
            return OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    supertonic = sup,
                    numThreads = threads.coerceIn(2, MAX_THREADS),
                    debug = false,
                    provider = "cpu",
                ),
                maxNumSentences = 1,
                silenceScale = 0.2f,
            )
        }

        /**
         * 1.0.88 — float 샘플([-1, 1], 1채널) → 16-bit little-endian PCM 바이트 (헤더 없음).
         * WAV 파일로 디스크에 쓰지 않고 AudioTrack 메모리 재생에 바로 넣는다. 순수 Kotlin — 단위 테스트 대상.
         */
        fun toPcm16(samples: FloatArray): ByteArray {
            val n = samples.size
            val out = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until n) {
                val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
                out.putShort(v.toShort())
            }
            return out.array()
        }

        /** 1.0.88 — 16-bit PCM 바이트를 AudioTrack.write(ShortArray) 용 short 배열로 바꾼다 (little-endian) */
        fun toPcmShorts(samples: FloatArray): ShortArray {
            val n = samples.size
            return ShortArray(n) { i ->
                (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
        }

        /**
         * float 샘플([-1, 1], 1채널) → 16-bit PCM WAV 바이트 (표준 44바이트 RIFF 헤더).
         * 순수 Kotlin — 단위 테스트 대상.
         */
        fun toWav(samples: FloatArray, sampleRate: Int): ByteArray {
            val sr = sampleRate.coerceAtLeast(8000)
            val n = samples.size
            val dataLen = n * 2
            val out = ByteBuffer.allocate(WAV_HEADER_SIZE + dataLen).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray(Charsets.US_ASCII))
            out.putInt(36 + dataLen)
            out.put("WAVE".toByteArray(Charsets.US_ASCII))
            out.put("fmt ".toByteArray(Charsets.US_ASCII))
            out.putInt(16)                  // PCM fmt chunk size
            out.putShort(1)                 // PCM
            out.putShort(1)                 // mono
            out.putInt(sr)
            out.putInt(sr * 2)              // byte rate
            out.putShort(2)                 // block align
            out.putShort(16)                // bits per sample
            out.put("data".toByteArray(Charsets.US_ASCII))
            out.putInt(dataLen)
            for (i in 0 until n) {
                val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
                out.putShort(v.toShort())
            }
            return out.array()
        }

        fun wav(samples: FloatArray, sampleRate: Int): ByteArray = toWav(samples, sampleRate)
    }
}
