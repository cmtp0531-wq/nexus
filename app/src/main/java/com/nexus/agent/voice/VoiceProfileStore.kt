package com.nexus.agent.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 1.0.67 — 호출어 음향 시그니처 (시간축 8구간 × 12밴드 정규화 프레임 시퀀스).
 *
 *  - "헤이 녹스" · "녹스야" 같은 호출어 발화 구간을 8개 시간 구간으로 나누고, 각 구간의 12밴드
 *    스펙트럼 에너지 분포(합 = 1)를 이어 붙인 96개 숫자다.
 *  - 상시 마이크 대기에서 큰 소리가 나면 직전 0.5초 + 직후 1.0초 오디오에서 같은 방식으로 시그니처를
 *    뽑아 등록된 호출어 템플릿과 비교한다. 템플릿이 기준 이상이면 SpeechRecognizer 없이도(화면 꺼짐 ·
 *    백그라운드에서도) 즉시 깨운다.
 */
data class WakeTemplate(
    /** 시간 구간 수 (기본 8) */
    val zones: Int = DEFAULT_ZONES,
    /** 밴드 수 (기본 12) */
    val bands: Int = DEFAULT_BANDS,
    /** zones × bands 를 순서대로 이어 붙인 정규화 에너지 분포 */
    val seq: List<Float> = emptyList(),
    /** 발화 구간 길이 (ms) */
    val durationMs: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("zones", zones)
        .put("bands", bands)
        .put("durationMs", durationMs)
        .put("seq", JSONArray().apply { seq.forEach { put(it.toDouble()) } })

    companion object {
        const val DEFAULT_ZONES = 8
        const val DEFAULT_BANDS = 12

        fun fromJson(o: JSONObject?): WakeTemplate? {
            if (o == null) return null
            val arr = o.optJSONArray("seq") ?: return null
            val zones = o.optInt("zones", DEFAULT_ZONES)
            val bands = o.optInt("bands", DEFAULT_BANDS)
            val need = zones * bands
            if (zones <= 0 || bands <= 0 || arr.length() < need) return null
            val seq = (0 until need).map { arr.optDouble(it, 0.0).toFloat() }
            if (seq.sum() <= 0f) return null
            return WakeTemplate(zones, bands, seq, o.optInt("durationMs", 0))
        }
    }
}

/**
 * 1.0.41 — 사용자 목소리 특징 프로필 (평균 피치 · 영교차율 · 스펙트럼 에너지 밴드).
 * 상시 마이크 대기가 "큰 소리"를 감지했을 때 이 프로필과 비교해 내 목소리인지 판단한다.
 *
 * 1.0.67 — 확장(기존 JSON 필드 avgPitchHz · zcr · bands · rms · frames 하위 호환 유지):
 *  - 12밴드 로그 스펙트럼(80Hz~4000Hz)
 *  - 피치 표준편차(pitchStdHz)
 *  - 호출어 음향 시그니처(wakeTemplates)
 */
data class VoiceProfile(
    /** 평균 피치 (Hz) */
    val avgPitchHz: Float,
    /** 영교차율 (0~1, 프레임 평균) */
    val zcr: Float,
    /** 스펙트럼 에너지 밴드 비율 (1.0.67: 12종, 합 = 1 · 1.0.66 이하 6종 JSON도 읽는다) */
    val bands: List<Float>,
    /** 평균 RMS (16-bit PCM) */
    val rms: Float,
    /** 유효(발화) 프레임 수 */
    val frames: Int = 0,
    /** 1.0.67 — 피치 표준편차 (Hz · 억양 변화 폭) */
    val pitchStdHz: Float = 0f,
    /** 1.0.67 — 등록된 호출어 음향 시그니처들 */
    val wakeTemplates: List<WakeTemplate> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("avgPitchHz", avgPitchHz.toDouble())
        .put("zcr", zcr.toDouble())
        .put("bands", JSONArray().apply { bands.forEach { put(it.toDouble()) } })
        .put("rms", rms.toDouble())
        .put("frames", frames)
        .put("bandCount", bands.size)
        .put("pitchStdHz", pitchStdHz.toDouble())
        .put("wakeTemplates", JSONArray().apply { wakeTemplates.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject?): VoiceProfile? {
            if (o == null) return null
            val arr = o.optJSONArray("bands") ?: return null
            val bands = (0 until arr.length()).map { arr.optDouble(it, 0.0).toFloat() }
            val p = o.optDouble("avgPitchHz", 0.0).toFloat()
            if (bands.isEmpty() || p <= 0f) return null
            val tplArr = o.optJSONArray("wakeTemplates")
            val templates = if (tplArr != null) {
                (0 until tplArr.length()).mapNotNull { WakeTemplate.fromJson(tplArr.optJSONObject(it)) }
            } else emptyList()
            return VoiceProfile(
                avgPitchHz = p,
                zcr = o.optDouble("zcr", 0.0).toFloat(),
                bands = bands,
                rms = o.optDouble("rms", 0.0).toFloat(),
                frames = o.optInt("frames", 0),
                pitchStdHz = o.optDouble("pitchStdHz", 0.0).toFloat(),
                wakeTemplates = templates,
            )
        }
    }
}

/** 1.0.67 — 실시간 목소리 테스트 감도 (엄격 / 보통 / 여유) */
enum class VoiceMatchSensitivity(val id: String, val label: String, val threshold: Float, val hint: String) {
    STRICT("strict", "엄격", 0.72f, "다른 사람 · TV 소리를 거의 통과시키지 않아요"),
    NORMAL("normal", "보통", 0.60f, "평소 사용에 맞는 균형 잡힌 기준이에요"),
    LENIENT("lenient", "여유", 0.50f, "감기 · 목소리 변화에도 잘 열려요");

    val thresholdPercent: Int get() = (threshold * 100f).roundToInt()

    companion object {
        fun fromId(id: String?): VoiceMatchSensitivity = entries.firstOrNull { it.id == id } ?: NORMAL
    }
}

/** 1.0.67 — 실시간 목소리 테스트 한 번의 결과 */
data class VoiceTestReading(
    /** 내 목소리 유사도 0~1 */
    val similarity: Float,
    /** 0~100 정수 (%) */
    val percent: Int,
    /** 고른 감도 기준을 넘었는지 */
    val matched: Boolean,
    /** 판단에 쓴 유효 발화 프레임 수 */
    val validFrames: Int,
    /** 그 순간 음압 (dB) */
    val db: Double = 0.0,
    /** 호출어 템플릿이 있을 때 템플릿 유사도 */
    val templateSimilarity: Float? = null,
)

/**
 * 1.0.41 — 목소리 특징 추출 · 유사도 계산 (순수 Kotlin · 단위 테스트 대상).
 * Android 의존성이 없어 PCM ShortArray 만으로 그대로 검증한다.
 *
 * 1.0.67 — 12밴드 로그 스펙트럼(80~4000Hz) + 피치 표준편차 + 호출어 템플릿 + 다중 샘플 병합.
 */
object VoiceProfileCalc {
    const val SAMPLE_RATE = 16000
    const val FRAME_MS = 30
    const val PITCH_MIN = 70.0
    const val PITCH_MAX = 400.0
    const val MIN_RMS = 250.0
    /** 스펙트럼 에너지 밴드 수 (1.0.67: 6 → 12) */
    const val BAND_COUNT = 12
    /** 밴드 범위 (Hz) */
    const val BAND_LOW_HZ = 80.0
    const val BAND_HIGH_HZ = 4000.0
    /** 학습 한 단계가 저장되려면 필요한 최소 유효 발화 프레임 수 (30ms × 5 ≈ 0.15초) */
    const val MIN_ENROLL_FRAMES = 5
    /** 실시간 테스트 · 짧은 비교에 필요한 최소 유효 프레임 */
    const val MIN_TEST_FRAMES = 2
    /** 호출어 템플릿을 만들 최소 유효 발화 프레임 */
    const val MIN_WAKE_TEMPLATE_FRAMES = 4
    /** 호출어 템플릿은 발화 시작부터 이 길이까지만 쓴다 ("헤이 녹스, 오늘 일정…" 처럼 뒤에 명령이 붙어도 호출어 부분 위주) */
    const val WAKE_TEMPLATE_MAX_MS = 1200L
    /** 프로필 하나에 보관할 호출어 템플릿 최대 개수 */
    const val MAX_WAKE_TEMPLATES = 6

    /** 1.0.67 — 12밴드 로그 간격 중심 주파수 (80Hz ~ 4000Hz) */
    val BAND_CENTERS: List<Double> = List(BAND_COUNT) { i ->
        val t = i.toDouble() / (BAND_COUNT - 1)
        BAND_LOW_HZ * Math.pow(BAND_HIGH_HZ / BAND_LOW_HZ, t)
    }

    /** 샘플 배열에서 목소리 특징을 뽑는다. 발화 프레임이 없으면 frames=0 · pitch=0. */
    fun extract(samples: ShortArray, sampleRate: Int = SAMPLE_RATE): VoiceProfile {
        val frameLen = (sampleRate * FRAME_MS / 1000).coerceAtLeast(64)
        val hop = frameLen / 2
        var frames = 0
        var pitchSum = 0.0
        var pitchSqSum = 0.0
        var pitchCount = 0
        var zcrSum = 0.0
        var rmsSum = 0.0
        val bandSum = DoubleArray(BAND_COUNT)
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
                    pitchSqSum += pitch.toDouble() * pitch
                    pitchCount++
                }
                for (b in 0 until BAND_COUNT) bandSum[b] += goertzel(frame, sampleRate, BAND_CENTERS[b])
            }
            i += hop
        }
        val total = bandSum.sum()
        val bands = if (total > 0.0) bandSum.map { (it / total).toFloat() } else List(BAND_COUNT) { 1f / BAND_COUNT }
        val meanPitch = if (pitchCount > 0) pitchSum / pitchCount else 0.0
        val pitchStd = if (pitchCount > 1) {
            sqrt((pitchSqSum / pitchCount - meanPitch * meanPitch).coerceAtLeast(0.0))
        } else 0.0
        return VoiceProfile(
            avgPitchHz = meanPitch.toFloat(),
            zcr = if (frames > 0) (zcrSum / frames).toFloat() else 0f,
            bands = bands,
            rms = if (frames > 0) (rmsSum / frames).toFloat() else 0f,
            frames = frames,
            pitchStdHz = pitchStd.toFloat(),
        )
    }

    /**
     * 1.0.82 — 유성음(피치 있는 발화) 프레임 수. 배경 음악·소음 속에서 음정 없는 반주·타악기·스치는 잡음을 걸러낸다.
     *  - 프레임 RMS ≥ [MIN_RMS] 이고 estimatePitch 가 0 이 아닌(70~400Hz 주기) 프레임만 센다.
     */
    fun voicedFrameCount(samples: ShortArray, sampleRate: Int = SAMPLE_RATE): Int {
        val frameLen = (sampleRate * FRAME_MS / 1000).coerceAtLeast(64)
        val hop = frameLen / 2
        var voiced = 0
        var i = 0
        while (i + frameLen <= samples.size) {
            val frame = DoubleArray(frameLen) { samples[i + it].toDouble() }
            var sumSq = 0.0
            for (v in frame) sumSq += v * v
            if (sqrt(sumSq / frameLen) >= MIN_RMS && estimatePitch(frame, sampleRate) > 0f) voiced++
            i += hop
        }
        return voiced
    }

    /**
     * 1.0.67 — 호출어 발화 구간에서 음향 시그니처(시간축 8구간 × 12밴드)를 뽑는다.
     *  - 유효 발화 구간의 시작부터 최대 [WAKE_TEMPLATE_MAX_MS] 까지를 8등분하고 각 구간의 정규화 밴드 분포를 기록.
     *  - 발화 프레임이 [MIN_WAKE_TEMPLATE_FRAMES] 미만이면 null.
     */
    fun extractWakeTemplate(
        samples: ShortArray,
        sampleRate: Int = SAMPLE_RATE,
        zones: Int = WakeTemplate.DEFAULT_ZONES,
        maxMs: Long = WAKE_TEMPLATE_MAX_MS,
    ): WakeTemplate? {
        val frameLen = (sampleRate * FRAME_MS / 1000).coerceAtLeast(64)
        val hop = frameLen / 2
        var first = -1
        var last = -1
        var voiced = 0
        var i = 0
        while (i + frameLen <= samples.size) {
            var sumSq = 0.0
            for (j in 0 until frameLen) {
                val v = samples[i + j].toDouble()
                sumSq += v * v
            }
            if (sqrt(sumSq / frameLen) >= MIN_RMS) {
                if (first < 0) first = i
                last = i + frameLen
                voiced++
            }
            i += hop
        }
        if (first < 0 || voiced < MIN_WAKE_TEMPLATE_FRAMES) return null
        val maxLen = (sampleRate * maxMs / 1000).toInt().coerceAtLeast(frameLen * 2)
        val spanEnd = minOf(last, first + maxLen)
        val spanLen = spanEnd - first
        if (spanLen < frameLen) return null
        val out = FloatArray(zones * BAND_COUNT)
        val zoneLen = spanLen.toDouble() / zones
        for (z in 0 until zones) {
            val zStart = first + (z * zoneLen).toInt()
            val zEnd = minOf(spanEnd, first + ((z + 1) * zoneLen).toInt())
            val acc = DoubleArray(BAND_COUNT)
            var cnt = 0
            var pos = zStart
            while (pos + frameLen <= samples.size && pos < zEnd) {
                val center = pos + frameLen / 2
                if (center >= zStart && center < maxOf(zEnd, zStart + 1)) {
                    val frame = DoubleArray(frameLen) { samples[pos + it].toDouble() }
                    var sumSq = 0.0
                    for (v in frame) sumSq += v * v
                    if (sqrt(sumSq / frameLen) >= MIN_RMS) {
                        for (b in 0 until BAND_COUNT) acc[b] += goertzel(frame, sampleRate, BAND_CENTERS[b])
                        cnt++
                    }
                }
                pos += hop
            }
            val total = acc.sum()
            if (cnt > 0 && total > 0.0) {
                for (b in 0 until BAND_COUNT) out[z * BAND_COUNT + b] = (acc[b] / total).toFloat()
            } else {
                for (b in 0 until BAND_COUNT) out[z * BAND_COUNT + b] = 1f / BAND_COUNT
            }
        }
        return WakeTemplate(zones, BAND_COUNT, out.toList(), spanLen * 1000 / sampleRate)
    }

    /**
     * 1.0.67 — 여러 단계(문장·컷)의 발화 특징을 프레임 수 가중 평균으로 하나의 프로필로 합친다.
     *  - 무음(frames=0) · 너무 짧은 발화(MIN_ENROLL_FRAMES 미만) · 피치 추정 실패는 이상치로 걸러낸다.
     *  - 유효 샘플이 없으면 frames=0 인 빈 프로필을 돌려준다.
     */
    fun mergeProfiles(samples: List<VoiceProfile>): VoiceProfile {
        val valid = samples.filter { it.frames >= MIN_ENROLL_FRAMES && it.avgPitchHz > 0f }
        if (valid.isEmpty()) {
            return VoiceProfile(0f, 0f, List(BAND_COUNT) { 1f / BAND_COUNT }, 0f, 0)
        }
        var wSum = 0.0
        var pitch = 0.0
        var pitchSq = 0.0
        var zcr = 0.0
        var rms = 0.0
        val bands = DoubleArray(BAND_COUNT)
        for (p in valid) {
            val w = p.frames.toDouble()
            wSum += w
            pitch += p.avgPitchHz * w
            pitchSq += (p.pitchStdHz.toDouble() * p.pitchStdHz + p.avgPitchHz.toDouble() * p.avgPitchHz) * w
            zcr += p.zcr * w
            rms += p.rms * w
            val b = resample(p.bands, BAND_COUNT)
            for (i in 0 until BAND_COUNT) bands[i] += b[i] * w
        }
        val meanPitch = pitch / wSum
        val varPitch = (pitchSq / wSum - meanPitch * meanPitch).coerceAtLeast(0.0)
        val bandSum = bands.sum()
        val outBands = if (bandSum > 0.0) bands.map { (it / bandSum).toFloat() } else List(BAND_COUNT) { 1f / BAND_COUNT }
        val templates = valid.flatMap { it.wakeTemplates }.take(MAX_WAKE_TEMPLATES)
        return VoiceProfile(
            avgPitchHz = meanPitch.toFloat(),
            zcr = (zcr / wSum).toFloat(),
            bands = outBands,
            rms = (rms / wSum).toFloat(),
            frames = valid.sumOf { it.frames },
            pitchStdHz = sqrt(varPitch).toFloat(),
            wakeTemplates = templates,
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

    /** 1.0.67 — 밴드 수가 다른(옛 6밴드 JSON ↔ 새 12밴드) 프로필도 비교할 수 있게 선형 보간으로 맞춘다 */
    private fun resample(x: List<Float>, n: Int): DoubleArray {
        if (x.isEmpty()) return DoubleArray(n)
        if (x.size == n) return DoubleArray(n) { x[it].toDouble() }
        val out = DoubleArray(n)
        val last = x.size - 1
        for (i in 0 until n) {
            val pos = if (n <= 1) 0.0 else i.toDouble() * last / (n - 1)
            val lo = pos.toInt().coerceIn(0, last)
            val hi = (lo + 1).coerceAtMost(last)
            val t = pos - lo
            out[i] = x[lo] * (1.0 - t) + x[hi] * t
        }
        return out
    }

    /** 1.0.67 — 밴드 벡터 코사인 유사도 (밴드 수가 다르면 12밴드로 리샘플) */
    fun bandCosine(x: List<Float>, y: List<Float>): Double {
        val a = resample(x, BAND_COUNT)
        val b = resample(y, BAND_COUNT)
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in 0 until BAND_COUNT) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na * nb)
        return if (denom <= 1e-12) 0.0 else (dot / denom).coerceIn(0.0, 1.0)
    }

    /**
     * 두 목소리 프로필 유사도 0~1.
     * 1.0.67 — 12밴드 코사인 45% · 평균 피치 30% · 피치 분포(표준편차) 15% · 영교차율 10%.
     */
    fun similarity(a: VoiceProfile, b: VoiceProfile): Float {
        if (a.frames <= 0 || b.frames <= 0) return 0f
        val pitchScore: Double = if (a.avgPitchHz <= 0f || b.avgPitchHz <= 0f) 0.0 else {
            val d = abs(ln(a.avgPitchHz.toDouble() / b.avgPitchHz.toDouble()))
            (1.0 - d / 0.35).coerceIn(0.0, 1.0)
        }
        val pitchStdScore: Double = when {
            a.pitchStdHz <= 0f && b.pitchStdHz <= 0f -> 1.0
            a.pitchStdHz <= 0f || b.pitchStdHz <= 0f -> 0.75   // 한쪽만 억양 정보가 없으면 중립값
            else -> {
                val hi = maxOf(a.pitchStdHz, b.pitchStdHz).toDouble().coerceAtLeast(15.0)
                (1.0 - abs(a.pitchStdHz - b.pitchStdHz).toDouble() / hi).coerceIn(0.0, 1.0)
            }
        }
        val bandScore = bandCosine(a.bands, b.bands)
        val zcrScore: Double = if (a.zcr <= 0f || b.zcr <= 0f) 0.0 else {
            val d = abs(a.zcr - b.zcr) / maxOf(a.zcr, b.zcr).coerceAtLeast(1e-4f)
            (1f - d.coerceIn(0f, 1f)).toDouble()
        }
        return (0.30 * pitchScore + 0.15 * pitchStdScore + 0.45 * bandScore + 0.10 * zcrScore)
            .coerceIn(0.0, 1.0).toFloat()
    }

    /** 1.0.67 — 두 호출어 템플릿(8구간 × 12밴드)의 코사인 유사도 0~1 */
    fun templateCosine(a: WakeTemplate, b: WakeTemplate): Float {
        val n = WakeTemplate.DEFAULT_ZONES * BAND_COUNT
        val x = resample(a.seq, n)
        val y = resample(b.seq, n)
        var dot = 0.0
        var nx = 0.0
        var ny = 0.0
        for (i in 0 until n) {
            dot += x[i] * y[i]
            nx += x[i] * x[i]
            ny += y[i] * y[i]
        }
        val denom = sqrt(nx * ny)
        return if (denom <= 1e-12) 0f else (dot / denom).coerceIn(0.0, 1.0).toFloat()
    }

    /**
     * 1.0.81 — 호출어 템플릿 점진 자동 보정: 기존 템플릿 85% + 새로 인식에 성공한 샘플 15% 가중 평균.
     * 쓸수록 사용자의 실제 발음·마이크 특성에 맞춰진다.
     */
    fun blendWakeTemplate(existing: WakeTemplate, fresh: WakeTemplate, freshWeight: Float = 0.15f): WakeTemplate {
        val n = WakeTemplate.DEFAULT_ZONES * BAND_COUNT
        val a = resample(existing.seq, n)
        val b = resample(fresh.seq, n)
        val w = freshWeight.coerceIn(0f, 0.5f).toDouble()
        val out = List(n) { i -> ((1.0 - w) * a[i] + w * b[i]).toFloat() }
        val dur = ((1.0 - w) * existing.durationMs + w * fresh.durationMs).toInt()
        return WakeTemplate(WakeTemplate.DEFAULT_ZONES, BAND_COUNT, out, dur)
    }

    /**
     * 1.0.81 — SpeechRecognizer 가 실제 호출어를 인식했을 때의 샘플로 프로필의 호출어 템플릿을 점진 보정한다.
     *  - 등록 템플릿이 없거나, 발화가 너무 짧거나(템플릿 추출 실패), 기존과 너무 동떨어진(유사도 0.55 미만) 잡음이면 null.
     */
    fun autoCalibrateWakeTemplate(
        profile: VoiceProfile,
        samples: ShortArray,
        sampleRate: Int = SAMPLE_RATE,
        freshWeight: Float = 0.15f,
    ): VoiceProfile? {
        if (profile.wakeTemplates.isEmpty()) return null
        val fresh = extractWakeTemplate(samples, sampleRate) ?: return null
        val existing = profile.wakeTemplates.maxByOrNull { templateCosine(it, fresh) } ?: return null
        if (templateCosine(existing, fresh) < 0.55f) return null
        val blended = blendWakeTemplate(existing, fresh, freshWeight)
        val rest = profile.wakeTemplates.filter { it !== existing }
        return profile.copy(wakeTemplates = (listOf(blended) + rest).take(MAX_WAKE_TEMPLATES))
    }

    /** 샘플에서 뽑은 호출어 템플릿과 프로필의 등록 템플릿들 중 가장 비슷한 값 (템플릿 없으면 null) */
    fun templateSimilarity(template: WakeTemplate?, profile: VoiceProfile?): Float? {
        if (template == null || profile == null || profile.wakeTemplates.isEmpty()) return null
        return profile.wakeTemplates.maxOfOrNull { templateCosine(template, it) }
    }

    /** PCM 오디오에서 바로 호출어 템플릿을 뽑아 프로필과 비교한다 (템플릿 미등록이면 null) */
    fun templateSimilarity(samples: ShortArray, profile: VoiceProfile?, sampleRate: Int = SAMPLE_RATE): Float? {
        if (profile == null || profile.wakeTemplates.isEmpty()) return null
        val tpl = extractWakeTemplate(samples, sampleRate) ?: return null
        return templateSimilarity(tpl, profile)
    }

    /** 1.0.67 — 실시간 목소리 테스트 한 번 평가 (감도 기준 통과 여부 포함) */
    fun evaluateTest(
        sample: VoiceProfile,
        profile: VoiceProfile,
        sensitivity: VoiceMatchSensitivity,
        db: Double = 0.0,
        templateSimilarity: Float? = null,
    ): VoiceTestReading {
        val valid = sample.frames >= MIN_TEST_FRAMES && sample.avgPitchHz > 0f
        val sim = if (valid) similarity(sample, profile) else 0f
        return VoiceTestReading(
            similarity = sim,
            percent = (sim * 100f).roundToInt().coerceIn(0, 100),
            matched = valid && sim >= sensitivity.threshold,
            validFrames = sample.frames,
            db = db,
            templateSimilarity = templateSimilarity,
        )
    }
}

/**
 * 1.0.41 — 내 목소리 등록 및 저장소.
 *  - `filesDir/voice_profile.json` 에 특징만 저장한다 (녹음 원본은 저장하지 않는다).
 *
 * 1.0.67 — 전용 학습 화면(`VoiceEnrollScreen`)을 위한 단계별 녹음 · 실시간 음량 · 다중 샘플 저장 ·
 * 실시간 목소리 테스트 루프를 추가했다.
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

    /** 1.0.67 — 한 단계 녹음 중인지 (학습 화면 버튼 · 게이지용) */
    private val _recording = MutableStateFlow(false)
    val recording: StateFlow<Boolean> = _recording

    /** 1.0.67 — 실시간 마이크 음량 게이지 (0~1) */
    private val _liveLevel = MutableStateFlow(0f)
    val liveLevel: StateFlow<Float> = _liveLevel

    /** 1.0.67 — 실시간 음압 (dB) */
    private val _liveDb = MutableStateFlow(0f)
    val liveDb: StateFlow<Float> = _liveDb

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

    /**
     * 1.0.81 — 호출어 인식 성공 시 모인 1.8초 링버퍼 샘플로 호출어 템플릿을 점진 보정해 저장한다.
     * 보정할 수 있는 샘플이 아니면 아무것도 바꾸지 않고 false.
     */
    fun calibrateWakeTemplate(samples: ShortArray, sampleRate: Int = VoiceProfileCalc.SAMPLE_RATE, freshWeight: Float = 0.15f): Boolean {
        val cur = _profile.value ?: load() ?: return false
        val next = VoiceProfileCalc.autoCalibrateWakeTemplate(cur, samples, sampleRate, freshWeight) ?: return false
        save(next)
        return true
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

    private fun publishLevel(db: Double) {
        _liveDb.value = db.toFloat()
        _liveLevel.value = ((db - 30.0) / 55.0).coerceIn(0.0, 1.0).toFloat()
    }

    /** [seconds]초 동안 마이크(16kHz PCM)로 목소리를 녹음해 특징을 추출·저장한다. (기존 3초 일괄 등록) */
    suspend fun enroll(seconds: Int = 3): Boolean = withContext(Dispatchers.IO) {
        if (_enrolling.value) return@withContext false
        _enrolling.value = true
        _progress.value = 0f
        _lastError.value = ""
        try {
            val p = recordInternal(seconds.toFloat(), withWakeTemplate = false) { _progress.value = it }
                ?: return@withContext false
            save(p)
            true
        } finally {
            _enrolling.value = false
            _progress.value = 0f
        }
    }

    /**
     * 1.0.67 — 학습 화면의 한 단계 녹음.
     *  - 녹음 중 [liveLevel] · [liveDb] 를 실시간으로 갱신한다.
     *  - 유효 발화 프레임이 [VoiceProfileCalc.MIN_ENROLL_FRAMES] 미만이거나 피치가 안 잡히면 저장하지 않고 null + [lastError].
     *  - [withWakeTemplate] 이면 "헤이 녹스" 같은 호출어 음향 시그니처를 함께 뽑아 프로필에 담는다.
     */
    suspend fun recordSample(seconds: Float = 3.2f, withWakeTemplate: Boolean = false): VoiceProfile? =
        recordInternal(seconds, withWakeTemplate, null)

    private suspend fun recordInternal(
        seconds: Float,
        withWakeTemplate: Boolean,
        onProgress: ((Float) -> Unit)?,
    ): VoiceProfile? = withContext(Dispatchers.IO) {
        if (_recording.value) return@withContext null
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _lastError.value = "마이크 권한이 없어 목소리를 등록할 수 없어요"
            return@withContext null
        }
        _recording.value = true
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
                return@withContext null
            }
            val total = (sr * seconds.coerceIn(1f, 8f)).toInt()
            val recorded = ShortArray(total)
            val chunk = ShortArray(1600)
            rec.startRecording()
            var read = 0
            while (read < total) {
                val want = minOf(chunk.size, total - read)
                val n = rec.read(chunk, 0, want)
                if (n <= 0) break
                System.arraycopy(chunk, 0, recorded, read, n)
                read += n
                publishLevel(WakeGate.dbOf(chunk, 0, n))
                onProgress?.invoke((read.toFloat() / total).coerceIn(0f, 1f))
            }
            runCatching { rec.stop() }
            val captured = recorded.copyOf(read)
            val profile = VoiceProfileCalc.extract(captured, sr)
            if (profile.frames < VoiceProfileCalc.MIN_ENROLL_FRAMES || profile.avgPitchHz <= 0f) {
                _lastError.value = "발화가 너무 짧거나 작게 잡혔어요. 안내 문장을 끝까지 또박또박 말해 주세요."
                return@withContext null
            }
            if (!withWakeTemplate) return@withContext profile
            val tpl = VoiceProfileCalc.extractWakeTemplate(captured, sr)
            if (tpl == null) {
                _lastError.value = "호출어 구간이 잘 안 잡혔어요. 조금 더 또박또박 말해 주세요."
                return@withContext null
            }
            profile.copy(wakeTemplates = listOf(tpl))
        } catch (e: Exception) {
            _lastError.value = "녹음 실패: ${e.message?.take(80) ?: e.javaClass.simpleName}"
            null
        } finally {
            runCatching { rec?.release() }
            _recording.value = false
            publishLevel(0.0)
        }
    }

    /**
     * 1.0.67 — 5단계(문장·호출어) 녹음을 다중 샘플로 병합해 저장한다.
     *  - 이상치(무음·너무 짧은 발화)는 [VoiceProfileCalc.mergeProfiles] 가 걸러낸다.
     *  - [save] 가 `onChange` 를 호출해 계정 클라우드 동기화까지 이어진다.
     */
    fun saveSamples(samples: List<VoiceProfile>): VoiceProfile? {
        val merged = VoiceProfileCalc.mergeProfiles(samples)
        if (merged.frames < VoiceProfileCalc.MIN_ENROLL_FRAMES || merged.avgPitchHz <= 0f) {
            _lastError.value = "유효한 발화가 부족해 목소리 프로필을 만들 수 없어요. 단계별로 다시 말해 주세요."
            return null
        }
        save(merged)
        return merged
    }

    /**
     * 1.0.67 — 실시간 목소리 테스트: 마이크를 계속 읽어 최근 발화(1.2초 창)를 프로필과 비교하고
     * 일치율 · 통과 여부를 [onReading] 으로 알려 준다. 호출한 코루틴을 취소하면 마이크를 닫고 끝난다.
     */
    suspend fun liveTest(
        profile: VoiceProfile,
        sensitivity: VoiceMatchSensitivity,
        onReading: suspend (VoiceTestReading) -> Unit,
    ) = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            _lastError.value = "마이크 권한이 없어 목소리 테스트를 할 수 없어요"
            return@withContext
        }
        val sr = VoiceProfileCalc.SAMPLE_RATE
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(sr * 2)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            _lastError.value = "마이크를 열 수 없어요. 다른 앱이 마이크를 쓰고 있는지 확인해 주세요."
            return@withContext
        }
        val ring = RingBuffer(sr * 14 / 10)
        val chunk = ShortArray(1600)
        var lastAt = 0L
        try {
            rec.startRecording()
            while (currentCoroutineContext().isActive) {
                val got = runCatching { rec.read(chunk, 0, chunk.size) }.getOrDefault(0)
                if (got <= 0) {
                    delay(20L)
                    continue
                }
                ring.write(chunk, 0, got)
                val db = WakeGate.dbOf(chunk, 0, got)
                publishLevel(db)
                if (db < TEST_MIN_DB) {
                    delay(20L)
                    continue
                }
                val now = System.nanoTime()
                if (now - lastAt < TEST_INTERVAL_NS) continue
                lastAt = now
                val window = ring.snapshotLast(sr * 12 / 10)
                val sample = VoiceProfileCalc.extract(window, sr)
                if (sample.frames < VoiceProfileCalc.MIN_TEST_FRAMES) continue
                val tpl = VoiceProfileCalc.templateSimilarity(window, profile)
                val reading = VoiceProfileCalc.evaluateTest(sample, profile, sensitivity, db, tpl)
                withContext(Dispatchers.Main) { onReading(reading) }
                delay(120L)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            _lastError.value = "목소리 테스트 실패: ${e.message?.take(80) ?: e.javaClass.simpleName}"
        } finally {
            runCatching { rec.stop() }
            runCatching { rec.release() }
            publishLevel(0.0)
        }
    }

    companion object {
        /** 실시간 테스트에서 이 음압(dB) 이상이면 분석한다 */
        const val TEST_MIN_DB = 42.0
        private const val TEST_INTERVAL_NS = 180_000_000L
    }
}
