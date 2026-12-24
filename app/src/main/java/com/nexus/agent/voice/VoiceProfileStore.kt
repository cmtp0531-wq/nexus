package com.nexus.agent.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * 1.0.41 — 사용자 목소리 특징 프로필 (평균 피치 · 영교차율 · 스펙트럼 에너지 밴드).
 * 상시 마이크 대기가 "큰 소리"를 감지했을 때 이 프로필과 비교해 내 목소리인지 판단한다.
 */
data class VoiceProfile(
    /** 평균 피치 (Hz) */
    val avgPitchHz: Float,
    /** 영교차율 (0~1, 프레임 평균) */
    val zcr: Float,
    /** 스펙트럼 에너지 밴드 비율 6종 (합 = 1) */
    val bands: List<Float>,
    /** 평균 RMS (16-bit PCM) */
    val rms: Float,
    /** 유효(발화) 프레임 수 */
    val frames: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("avgPitchHz", avgPitchHz.toDouble())
        .put("zcr", zcr.toDouble())
        .put("bands", JSONArray().apply { bands.forEach { put(it.toDouble()) } })
        .put("rms", rms.toDouble())
        .put("frames", frames)

    companion object {
        fun fromJson(o: JSONObject?): VoiceProfile? {
            if (o == null) return null
            val arr = o.optJSONArray("bands") ?: return null
            val bands = (0 until arr.length()).map { arr.optDouble(it, 0.0).toFloat() }
            val p = o.optDouble("avgPitchHz", 0.0).toFloat()
            if (bands.isEmpty() || p <= 0f) return null
            return VoiceProfile(
                avgPitchHz = p,
                zcr = o.optDouble("zcr", 0.0).toFloat(),
                bands = bands,
                rms = o.optDouble("rms", 0.0).toFloat(),
                frames = o.optInt("frames", 0),
            )
        }
    }
}

/**
 * 1.0.41 — 목소리 특징 추출 · 유사도 계산 (순수 Kotlin · 단위 테스트 대상).
 * Android 의존성이 없어 PCM ShortArray 만으로 그대로 검증한다.
 */
object VoiceProfileCalc {
    const val SAMPLE_RATE = 16000
    const val FRAME_MS = 30
    const val PITCH_MIN = 70.0
    const val PITCH_MAX = 400.0
    const val MIN_RMS = 250.0
    /** 스펙트럼 에너지 밴드 중심 주파수 (Hz) */
    val BAND_CENTERS: List<Double> = listOf(150.0, 300.0, 600.0, 1200.0, 2400.0, 3600.0)

    /** 샘플 배열에서 목소리 특징을 뽑는다. 발화 프레임이 없으면 frames=0 · pitch=0. */
    fun extract(samples: ShortArray, sampleRate: Int = SAMPLE_RATE): VoiceProfile {
        val frameLen = (sampleRate * FRAME_MS / 1000).coerceAtLeast(64)
        val hop = frameLen / 2
        var frames = 0
        var pitchSum = 0.0
        var pitchCount = 0
        var zcrSum = 0.0
        var rmsSum = 0.0
        val bandSum = DoubleArray(BAND_CENTERS.size)
        var i = 0
        while (i + frameLen <= samples.size) {
            val frame = DoubleArray(frameLen) { samples[i + it].toDouble() }
            var sumSq = 0.0
            var crossings = 0
            for (j in 0 until frameLen) {
                sumSq += frame[j] * frame[j]
                if (j > 0 && (frame[j] >= 0) != (frame[j - 1] >= 0)) crossings++
            }
            val rms = sqrt(sumSq / frameLen)
            if (rms >= MIN_RMS) {
                frames++
                rmsSum += rms
                zcrSum += crossings.toDouble() / (frameLen - 1)
                val pitch = estimatePitch(frame, sampleRate)
                if (pitch > 0f) {
                    pitchSum += pitch
                    pitchCount++
                }
                for (b in BAND_CENTERS.indices) bandSum[b] += goertzel(frame, sampleRate, BAND_CENTERS[b])
            }
            i += hop
        }
        val total = bandSum.sum()
        val bands = if (total > 0.0) bandSum.map { (it / total).toFloat() } else List(BAND_CENTERS.size) { 1f / BAND_CENTERS.size }
        return VoiceProfile(
            avgPitchHz = if (pitchCount > 0) (pitchSum / pitchCount).toFloat() else 0f,
            zcr = if (frames > 0) (zcrSum / frames).toFloat() else 0f,
            bands = bands,
            rms = if (frames > 0) (rmsSum / frames).toFloat() else 0f,
            frames = frames,
        )
    }

    /** 자기상관(autocorrelation)으로 기본 주파수를 추정한다. 신뢰도가 낮으면 0. */
    fun estimatePitch(frame: DoubleArray, sampleRate: Int): Float {
        val minLag = (sampleRate / PITCH_MAX).toInt().coerceAtLeast(1)
        val maxLag = (sampleRate / PITCH_MIN).toInt().coerceAtMost(frame.size / 2)
        if (maxLag <= minLag) return 0f
        val norms = DoubleArray(maxLag + 1)
        var best = 0.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            var e1 = 0.0
            var e2 = 0.0
            val n = frame.size - lag
            for (j in 0 until n) {
                corr += frame[j] * frame[j + lag]
                e1 += frame[j] * frame[j]
                e2 += frame[j + lag] * frame[j + lag]
            }
            val v = corr / (sqrt(e1 * e2) + 1e-9)
            norms[lag] = v
            if (v > best) best = v
        }
        if (best < 0.45) return 0f
        // 가장 높은 피크는 보통 배수 주기(반주파수)에서 더 정확히 나오므로, 기준 이상인 '가장 짧은 주기'의 국소 피크를 고른다 (옥타브 오류 방지)
        for (lag in minLag + 1 until maxLag) {
            if (norms[lag] >= best * 0.9 && norms[lag] >= norms[lag - 1] && norms[lag] >= norms[lag + 1]) {
                return sampleRate.toFloat() / lag
            }
        }
        return 0f
    }

    /** Goertzel 알고리즘으로 한 주파수의 에너지를 계산한다. */
    fun goertzel(frame: DoubleArray, sampleRate: Int, freq: Double): Double {
        val w = 2.0 * Math.PI * freq / sampleRate
        val coeff = 2.0 * cos(w)
        var s1 = 0.0
        var s2 = 0.0
        for (x in frame) {
            val s0 = x + coeff * s1 - s2
            s2 = s1
            s1 = s0
        }
        val power = s1 * s1 + s2 * s2 - coeff * s1 * s2
        return (power.coerceAtLeast(0.0)) / frame.size
    }

    fun cosine(x: List<Float>, y: List<Float>): Double {
        val n = minOf(x.size, y.size)
        if (n == 0) return 0.0
        var dot = 0.0
        var nx = 0.0
        var ny = 0.0
        for (i in 0 until n) {
            dot += x[i] * y[i]
            nx += x[i] * x[i]
            ny += y[i] * y[i]
        }
        val denom = sqrt(nx * ny)
        return if (denom <= 1e-9) 0.0 else (dot / denom).coerceIn(0.0, 1.0)
    }

    /** 두 목소리 프로필 유사도 0~1 (피치 45% · 스펙트럼 밴드 40% · 영교차율 15%) */
    fun similarity(a: VoiceProfile, b: VoiceProfile): Float {
        if (a.frames <= 0 || b.frames <= 0) return 0f
        val pitchScore: Double = if (a.avgPitchHz <= 0f || b.avgPitchHz <= 0f) 0.0 else {
            val d = abs(ln(a.avgPitchHz.toDouble() / b.avgPitchHz.toDouble()))
            (1.0 - d / 0.35).coerceIn(0.0, 1.0)
        }
        val bandScore = cosine(a.bands, b.bands)
        val zcrScore: Double = if (a.zcr <= 0f || b.zcr <= 0f) 0.0 else {
            val d = abs(a.zcr - b.zcr) / maxOf(a.zcr, b.zcr).coerceAtLeast(1e-4f)
            (1f - d.coerceIn(0f, 1f)).toDouble()
        }
        return (0.45 * pitchScore + 0.40 * bandScore + 0.15 * zcrScore).coerceIn(0.0, 1.0).toFloat()
    }
}

/**
 * 1.0.41 — 내 목소리 등록(3초 녹음) 및 저장소.
 *  - `filesDir/voice_profile.json` 에 특징만 저장한다 (녹음 원본은 저장하지 않는다).
 */
class VoiceProfileStore(context: Context) {
    private val ctx: Context = context.applicationContext
    private val file: File get() = File(ctx.filesDir, "voice_profile.json")

    private val _profile = MutableStateFlow<VoiceProfile?>(null)
    val profile: StateFlow<VoiceProfile?> = _profile

    private val _enrolling = MutableStateFlow(false)
    val enrolling: StateFlow<Boolean> = _enrolling

    private val _progress = MutableStateFlow(0f)
    val progress: StateFlow<Float> = _progress

    private val _lastError = MutableStateFlow("")
    val lastError: StateFlow<String> = _lastError

    /** 1.0.65 — 내 목소리 프로필이 등록·삭제될 때 계정 동기화(FirebaseSync)에 알린다 */
    var onChange: (() -> Unit)? = null
    private var suppressOnChange = false

    init {
        _profile.value = load()
    }

    fun hasProfile(): Boolean = _profile.value != null

    fun load(): VoiceProfile? = runCatching {
        if (file.exists()) VoiceProfile.fromJson(JSONObject(file.readText())) else null
    }.getOrNull()

    fun save(p: VoiceProfile) {
        runCatching { file.writeText(p.toJson().toString()) }
        _profile.value = p
        if (!suppressOnChange) onChange?.invoke()
    }

    fun clear() {
        runCatching { if (file.exists()) file.delete() }
        _profile.value = null
        if (!suppressOnChange) onChange?.invoke()
    }

    /** 1.0.65 — 계정 동기화용 내 목소리 프로필 JSON (미등록이면 빈 문자열) */
    fun exportJson(): String = (_profile.value ?: load())?.toJson()?.toString().orEmpty()

    /** 1.0.65 — 클라우드에서 내려온 내 목소리 프로필 JSON 을 적용한다 (업로드 역호출 없음) */
    fun applyJson(json: String?) {
        val t = json?.trim().orEmpty()
        suppressOnChange = true
        try {
            if (t.isEmpty() || t == "null") {
                runCatching { if (file.exists()) file.delete() }
                _profile.value = null
                return
            }
            val p = runCatching { VoiceProfile.fromJson(JSONObject(t)) }.getOrNull() ?: return
            runCatching { file.writeText(p.toJson().toString()) }
            _profile.value = p
        } finally {
            suppressOnChange = false
        }
    }

    /** [seconds]초 동안 마이크(16kHz PCM)로 목소리를 녹음해 특징을 추출·저장한다. */
    suspend fun enroll(seconds: Int = 3): Boolean = withContext(Dispatchers.IO) {
        if (_enrolling.value) return@withContext false
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _lastError.value = "마이크 권한이 없어 목소리를 등록할 수 없어요"
            return@withContext false
        }
        _enrolling.value = true
        _progress.value = 0f
        _lastError.value = ""
        var rec: AudioRecord? = null
        try {
            val sr = VoiceProfileCalc.SAMPLE_RATE
            val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                .coerceAtLeast(sr * 2)
            rec = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                _lastError.value = "마이크를 열 수 없어요. 다른 앱이 마이크를 쓰고 있는지 확인해 주세요."
                return@withContext false
            }
            val total = sr * seconds.coerceIn(1, 10)
            val samples = ShortArray(total)
            rec.startRecording()
            var read = 0
            while (read < total) {
                val n = rec.read(samples, read, minOf(4096, total - read))
                if (n <= 0) break
                read += n
                _progress.value = (read.toFloat() / total).coerceIn(0f, 1f)
            }
            runCatching { rec.stop() }
            val profile = VoiceProfileCalc.extract(samples.copyOf(read), sr)
            if (profile.frames < 3 || profile.avgPitchHz <= 0f) {
                _lastError.value = "목소리가 잘 안 잡혔어요. 조금 크게 '안녕하세요, 제 목소리입니다'라고 말해 보세요."
                return@withContext false
            }
            save(profile)
            true
        } catch (e: Exception) {
            _lastError.value = "녹음 실패: ${e.message?.take(80) ?: e.javaClass.simpleName}"
            false
        } finally {
            runCatching { rec?.release() }
            _enrolling.value = false
            _progress.value = 0f
        }
    }
}
