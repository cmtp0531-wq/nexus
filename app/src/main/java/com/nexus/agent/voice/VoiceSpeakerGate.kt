package com.nexus.agent.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/**
 * 1.0.65 — "전화 통화 · 음성 메시지에 내 목소리만 전달" 순수 정책 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  - 설정 [com.nexus.agent.data.Settings.voiceOnlyFilterEnabled] 가 켜져 있고 **등록된 내 목소리 프로필이 있을 때만** 필터가 동작한다.
 *  - 프로필이 없으면 누가 말하든 그대로 통과(기존과 동일하게 동작).
 *  - 유효 발화 프레임이 모자라 판단할 근거가 없으면 막지 않는다(안전한 기본값).
 *  - 유효 프레임이 잡혔는데 유사도가 임계값(0.50) 미만이면 타인 목소리 · TV 소리로 보고 AI 에 전달하지 않는다.
 */
object VoiceSpeakerGate {
    /** 내 목소리 판정 임계값 — 상시 대기 화자 기준(WakeGate.MIN_SIMILARITY 0.50f)과 같은 값을 쓴다 */
    const val FILTER_THRESHOLD = WakeGate.MIN_SIMILARITY
    /** 화자를 판단하려면 유효(발화) 프레임이 이만큼 있어야 한다 (30ms 프레임 기준 2개) */
    const val MIN_VALID_FRAMES = 2
    /** 듣기 전 화자 확인: 80ms 조각으로 음압을 보다가 큰 소리가 나면 0.28초를 모아 비교한다 */
    const val POLL_MS = 80L
    const val CAPTURE_MS = 280L
    /** 화자 확인을 시작하는 최소 음압 (dB) */
    const val GATE_DB_DEFAULT = 46
    /** 내 목소리가 한 번도 안 잡히면 이만큼 기다린 뒤 듣기를 접는다 */
    const val MAX_WAIT_MS = 12_000L
    /** 타인 목소리로 막혔을 때 다음 확인까지 잠깐 쉬는 시간 */
    const val BLOCK_PAUSE_MS = 220L

    enum class Result { PASS, SILENT }

    /** 이 상태에서 화자 필터가 실제로 동작하는가 (설정 ON + 내 목소리 프로필 등록됨) */
    fun shouldFilter(filterEnabled: Boolean, hasProfile: Boolean): Boolean = filterEnabled && hasProfile

    /**
     * 1.0.74 — 듣기 전에 별도 AudioRecord 화자 확인 게이트를 다시 열어야 하는가.
     *  - 설정 ON + 내 목소리 프로필이 있어도 **이미 능동 통화 중**(통화 버튼으로 시작 · 통화 중 재청취 · 연속 통화 턴)이면
     *    매 턴 마이크를 두 번 열고 닫지 않고 곧바로 SpeechRecognizer 를 켠다.
     *  - 평소 대기(호출어 감시)에서는 기존 화자 필터를 그대로 유지한다.
     */
    fun shouldGateBeforeListen(filterEnabled: Boolean, hasProfile: Boolean, callActive: Boolean): Boolean =
        !callActive && shouldFilter(filterEnabled, hasProfile)

    /**
     * 화자 필터 정책:
     *  - 설정 OFF 또는 프로필 미등록 → 통과
     *  - 유사도 없음 / 유효 프레임 부족 → 판단 보류(막지 않음)
     *  - 유사도가 [threshold] 이상 → 내 목소리(통과), 미만 → 타인(차단)
     */
    fun allows(
        filterEnabled: Boolean,
        hasProfile: Boolean,
        similarity: Float?,
        validFrames: Int,
        threshold: Float = FILTER_THRESHOLD,
    ): Boolean {
        if (!shouldFilter(filterEnabled, hasProfile)) return true
        if (similarity == null || validFrames < MIN_VALID_FRAMES) return true
        return similarity >= threshold
    }

    /** PCM 샘플과 등록 프로필을 직접 비교하는 정책 함수 */
    fun allowsSamples(
        filterEnabled: Boolean,
        hasProfile: Boolean,
        profile: VoiceProfile?,
        samples: ShortArray,
        sampleRate: Int = WakeGate.SAMPLE_RATE,
        threshold: Float = FILTER_THRESHOLD,
    ): Boolean {
        if (!shouldFilter(filterEnabled, hasProfile) || profile == null) return true
        val sample = VoiceProfileCalc.extract(samples, sampleRate)
        val sim = if (sample.frames > 0) VoiceProfileCalc.similarity(sample, profile) else null
        return allows(filterEnabled, hasProfile, sim, sample.frames, threshold)
    }

    /** 16-bit little-endian PCM 바이트(모노) → ShortArray */
    fun pcmBytesToShorts(bytes: ByteArray, length: Int = bytes.size): ShortArray {
        val n = length.coerceAtMost(bytes.size) / 2
        if (n <= 0) return ShortArray(0)
        val out = ShortArray(n)
        for (i in 0 until n) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt()
            out[i] = ((hi shl 8) or lo).toShort()
        }
        return out
    }

    fun pollSamples(sampleRate: Int = WakeGate.SAMPLE_RATE, pollMs: Long = POLL_MS): Int =
        (sampleRate * pollMs / 1000L).toInt().coerceAtLeast(160)

    fun captureSamples(sampleRate: Int = WakeGate.SAMPLE_RATE, captureMs: Long = CAPTURE_MS): Int =
        (sampleRate * captureMs / 1000L).toInt().coerceAtLeast(1600)

    /** 통화 화면 · 음성 입력 상태에 보여 줄 짧은 문구 */
    fun statusLabel(filterEnabled: Boolean, hasProfile: Boolean): String = when {
        !filterEnabled -> ""
        !hasProfile -> "내 목소리 미등록 · 모두 들려요"
        else -> "내 목소리만 듣기"
    }
}

/**
 * 1.0.65 — 듣기 전 짧은 화자 확인 게이트 (AudioRecord).
 *
 * Android 에서 [android.speech.SpeechRecognizer] 와 [AudioRecord] 를 동시에 열면 마이크 충돌(한쪽이 무음)이 나는 기기가 많다.
 * 그래서 통화·음성 메시지 듣기를 시작하기 전에만 아주 짧게(80ms 음압 감지 + 0.28초 캡처) 내 목소리인지 확인하고,
 * 녹음기를 **먼저 놓은 뒤** SpeechRecognizer 를 실행한다. 내 목소리가 확인되면 즉시 PASS,
 * 크게 말해도 내 목소리가 아니면(TV·다른 사람) 계속 기다리며 막는다(MAX_WAIT_MS 뒤 SILENT).
 */
class SpeakerGate(
    private val ctx: Context,
    private val profileStore: VoiceProfileStore,
    private val filterEnabled: () -> Boolean,
    private val dbThreshold: Int = VoiceSpeakerGate.GATE_DB_DEFAULT,
) {
    suspend fun awaitMyVoice(maxWaitMs: Long = VoiceSpeakerGate.MAX_WAIT_MS): VoiceSpeakerGate.Result = withContext(Dispatchers.IO) {
        val profile = profileStore.load()
        // 필터 OFF 이거나 프로필 미등록이면 화자 확인 없이 바로 듣는다
        if (!VoiceSpeakerGate.shouldFilter(filterEnabled(), profile != null) || profile == null) {
            return@withContext VoiceSpeakerGate.Result.PASS
        }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return@withContext VoiceSpeakerGate.Result.PASS
        }
        val sr = WakeGate.SAMPLE_RATE
        val pollLen = VoiceSpeakerGate.pollSamples()
        val capLen = VoiceSpeakerGate.captureSamples()
        val minBuf = runCatching {
            AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        }.getOrDefault(sr * 2).coerceAtLeast(sr * 2)
        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
            )
        }.getOrNull() ?: return@withContext VoiceSpeakerGate.Result.PASS
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return@withContext VoiceSpeakerGate.Result.PASS
            runCatching { rec.startRecording() }
            val deadline = SystemClock.elapsedRealtime() + maxWaitMs
            val poll = ShortArray(pollLen)
            while (currentCoroutineContext().isActive && SystemClock.elapsedRealtime() < deadline) {
                val n = runCatching { rec.read(poll, 0, pollLen) }.getOrDefault(0)
                if (n <= 0) {
                    delay(60L)
                    continue
                }
                val db = WakeGate.dbOf(poll, 0, n)
                if (!WakeGate.isWake(db, dbThreshold)) continue
                // 큰 소리 감지 — 짧게 모아 내 목소리인지 비교한다
                val capture = ShortArray(capLen)
                var filled = minOf(n, capLen)
                System.arraycopy(poll, 0, capture, 0, filled)
                while (filled < capLen && currentCoroutineContext().isActive) {
                    val got = runCatching { rec.read(capture, filled, minOf(pollLen, capLen - filled)) }.getOrDefault(0)
                    if (got <= 0) break
                    filled += got
                }
                if (VoiceSpeakerGate.allowsSamples(true, true, profile, capture.copyOf(filled), sr)) {
                    return@withContext VoiceSpeakerGate.Result.PASS
                }
                // 타인 목소리 · TV 소리 — 전달하지 않고 다음 발화를 기다린다
                delay(VoiceSpeakerGate.BLOCK_PAUSE_MS)
            }
            VoiceSpeakerGate.Result.SILENT
        } finally {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
    }
}
