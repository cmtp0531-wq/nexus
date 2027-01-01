package com.nexus.agent.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/**
 * 1.0.80 — 통화 중 말 중간 끊기(Barge-in) 판정 순수 로직 (단위 테스트 대상).
 *
 *  - AI 가 말하는(SPEAKING) 동안에도 마이크를 계속 열어 두고, 사용자가 말을 걸면 즉시 발화를 끊는다.
 *  - 스피커에서 나오는 TTS 소리로 스스로 끊기지(자폭) 않도록:
 *    ① `VOICE_COMMUNICATION` 입력 + `AcousticEchoCanceler` 로 에코를 최대한 제거하고
 *    ② 주변 소음 + [NOISE_OFFSET] dB 이상인 소리가 [requiredFrames] 프레임 연속으로 이어져야 하며
 *    ③ 내 목소리 프로필이 있으면 화자 유사도([MIN_SPEAKER_SIMILARITY])까지 통과해야 한다.
 */
object BargeInGate {
    const val SAMPLE_RATE = 16000
    const val FRAME_MS = 100L
    /** 1.0.81 — 평소 목소리로도 말 중간에 끊을 수 있게 현실화: 50~66dB · 주변소음+9dB
     *  1.0.90 — 에코 자가 끊김 방지: 연속 4프레임(≈0.4초) + 스피커 재생 중 소음 대비 +10dB 또는 62dB 이상
     *           (단 정말 가깝게 크게 말하면(75dB 이상) 1프레임에 즉시 끊는다). */
    const val MIN_DB = 50.0
    const val NOISE_OFFSET = 9.0
    const val MAX_DB = 66.0
    const val NOISE_FLOOR_ALPHA = 0.15
    /** 1.0.90 — 프로필 유무와 무관하게 연속 4프레임 이상이어야 말을 끊는다 (2프레임 자가 끊김 방지) */
    const val REQUIRED_FRAMES_NO_PROFILE = 4
    const val REQUIRED_FRAMES_PROFILE = 4
    const val MIN_SPEAKER_SIMILARITY = 0.42f
    /**
     * 1.0.112 — "녹스가 말하는 중에는 내가 말을 못한다" 수리: 말 시작 직후 에코 안정화 유예를 450ms → 300ms 로 줄여
     *  첫 문장 안에서도 바로 끼어들 수 있게 한다. (그 뒤로는 4프레임 연속 + 스피커 출력보다 높은 음압/연속 프레임을 요구해
     *  에코로 인한 자기 끊김은 계속 막는다)
     */
    const val START_GRACE_MS = 300L
    /** 1.0.90 — 스피커 재생 중 추가 기준: 기준 소음 대비 이만큼(+10dB) 이상 올라야 하거나 */
    const val SPEAKER_NOISE_OFFSET = 10.0
    /** 1.0.90 — 스피커 재생 중 추가 기준: 이 음압(62dB) 이상이어야 한다 */
    const val SPEAKER_PEAK_MIN_DB = 62.0
    /** 1.0.90 — 정말 크게/가깝게 말한 경우(75dB 이상): 화자 허용 시 즉시(1프레임) 끊는다 */
    const val IMMEDIATE_DB = 75.0
    /** 화자 비교에 쓰는 최근 오디오 길이 */
    const val SPEAKER_WINDOW_MS = 1200L

    fun frameSamples(sampleRate: Int = SAMPLE_RATE, frameMs: Long = FRAME_MS): Int =
        (sampleRate * frameMs / 1000L).toInt().coerceAtLeast(160)

    fun speakerWindowSamples(sampleRate: Int = SAMPLE_RATE, windowMs: Long = SPEAKER_WINDOW_MS): Int =
        (sampleRate * windowMs / 1000L).toInt().coerceAtLeast(1600)

    /** 1.0.81 — 지금 말 중간 끊기 판정 문턱 dB (주변 소음 + 9dB, 50~66dB) */
    fun thresholdDb(noiseFloorDb: Double?): Double =
        max(MIN_DB, (noiseFloorDb ?: 40.0) + NOISE_OFFSET).coerceAtMost(MAX_DB)

    fun updateNoiseFloor(current: Double?, db: Double, alpha: Double = NOISE_FLOOR_ALPHA): Double =
        if (current == null) db.coerceIn(0.0, WakeGate.DB_SCALE_MAX)
        else (current + alpha * (db - current)).coerceIn(0.0, WakeGate.DB_SCALE_MAX)

    fun requiredFrames(hasProfile: Boolean): Int =
        if (hasProfile) REQUIRED_FRAMES_PROFILE else REQUIRED_FRAMES_NO_PROFILE

    fun speakerAllows(similarity: Float?, hasProfile: Boolean, threshold: Float = MIN_SPEAKER_SIMILARITY): Boolean =
        !hasProfile || (similarity != null && similarity >= threshold)

    /**
     * 지금 이 프레임에서 발화를 끊어야 하는가.
     *  - [db] 가 문턱 미만이면 절대 끊지 않는다 (TTS 소리·조용한 방).
     *  - [loudStreak] 가 필요 프레임 수 이상이어야 한다.
     *  - 내 목소리 프로필이 있으면 화자 유사도가 기준 이상이어야 한다.
     */
    /**
     * 1.0.82 — 배경 음악 재생 중에는 내 목소리 프로필이 없으면 음악 소리만으로 말을 끊지 않는다.
     *  - 재생 중 + 프로필 없음: 어디까지가 음악이고 어디부터 사용자 목소리인지 구분할 수 없어 절대 끊지 않는다.
     */
    fun shouldInterrupt(
        loudStreak: Int,
        db: Double,
        thresholdDb: Double,
        hasProfile: Boolean,
        speakerSimilarity: Float?,
        mediaActive: Boolean = false,
        noiseFloorDb: Double? = null,
        speakerPlaying: Boolean = true,
        elapsedMs: Long = Long.MAX_VALUE,
    ): Boolean {
        if (mediaActive && !hasProfile) return false
        // 1.0.90 — 말 시작 직후 450ms 는 에코 안정화 유예 (스피커 소리가 마이크로 돌아오는 시간)
        if (elapsedMs < START_GRACE_MS) return false
        if (db < thresholdDb) return false
        if (speakerPlaying) {
            // 스피커 재생 중: 기준 소음 대비 +10dB 이상 올라왔거나 62dB 이상이어야 한다
            val floor = noiseFloorDb ?: 40.0
            val loudEnough = db >= floor + SPEAKER_NOISE_OFFSET || db >= SPEAKER_PEAK_MIN_DB
            if (!loudEnough) return false
        }
        val need = if (db >= IMMEDIATE_DB) 1 else requiredFrames(hasProfile)
        if (loudStreak < need) return false
        return speakerAllows(speakerSimilarity, hasProfile)
    }
}

/**
 * 1.0.80 — 말하는 동안 마이크를 계속 열어 두고 사용자 발화(Barge-in)를 감지하는 감시기.
 *  - `VOICE_COMMUNICATION` AudioRecord + AcousticEchoCanceler(가능하면) 로 TTS 에코를 줄인다.
 *  - 감지되면 [onBargeIn] (메인 스레드)을 부르고 스스로 마이크를 반납한다.
 *  - [stop] 으로 언제든 멈출 수 있다 (통화 종료·일시정지·발화 끝).
 */
class BargeInMonitor(
    private val context: Context,
    private val profileStore: VoiceProfileStore?,
) {
    @Volatile private var job: Job? = null
    @Volatile private var running = false

    val isRunning: Boolean get() = running

    fun start(scope: CoroutineScope, onBargeIn: () -> Unit) {
        if (running) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        running = true
        job = scope.launch(Dispatchers.IO) {
            val sr = BargeInGate.SAMPLE_RATE
            val frameLen = BargeInGate.frameSamples()
            val minBuf = runCatching {
                AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            }.getOrDefault(sr * 2).coerceAtLeast(sr * 2)
            // 1.0.112 — 일부 기기에서 VOICE_COMMUNICATION 소스가 마이크를 못 잡으면 VOICE_RECOGNITION → MIC 순서로 폴백한다
            fun openRec(source: Int): AudioRecord? = runCatching {
                AudioRecord(
                    source, sr,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
                )
            }.getOrNull()?.takeIf { it.state == AudioRecord.STATE_INITIALIZED }
            var rec = openRec(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                ?: openRec(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                ?: openRec(MediaRecorder.AudioSource.MIC)
            if (rec == null) {
                // 마이크가 아직 정리 중일 수 있어 잠깐 기다렸다 한 번 더 시도한다
                delay(90L)
                rec = openRec(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            }
            if (rec == null) {
                running = false
                return@launch
            }
            val aec = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.enabled = true } }.getOrNull()
            val ns = runCatching { NoiseSuppressor.create(rec.audioSessionId)?.also { it.enabled = true } }.getOrNull()
            // 1.0.82 — 배경 음악·에코가 남아 있는 동안에도 사용자 목소리를 인식하도록 자동 게인까지 붙인다
            val agc = runCatching { AutomaticGainControl.create(rec.audioSessionId)?.also { it.enabled = true } }.getOrNull()
            val ring = RingBuffer(WakeGate.ringSamples())
            val frame = ShortArray(frameLen)
            var noiseFloor: Double? = null
            var streak = 0
            val startedAt = SystemClock.elapsedRealtime()
            val profile = runCatching { profileStore?.load() }.getOrNull()
            try {
                runCatching { rec.startRecording() }
                while (running && currentCoroutineContext().isActive) {
                    val n = runCatching { rec.read(frame, 0, frameLen) }.getOrDefault(0)
                    if (n <= 0) {
                        delay(30L)
                        continue
                    }
                    if (SystemClock.elapsedRealtime() - startedAt < BargeInGate.START_GRACE_MS) continue
                    ring.write(frame, 0, n)
                    val db = WakeGate.dbOf(frame, 0, n)
                    val th = BargeInGate.thresholdDb(noiseFloor)
                    val mediaActive = runCatching { context.getSystemService(AudioManager::class.java)?.isMusicActive == true }.getOrDefault(false)
                    if (db < th) {
                        streak = 0
                        noiseFloor = BargeInGate.updateNoiseFloor(noiseFloor, db)
                        continue
                    }
                    streak++
                    var sim: Float? = null
                    if (profile != null) {
                        val win = ring.snapshotLast(min(BargeInGate.speakerWindowSamples(), ring.capacity))
                        val sample = VoiceProfileCalc.extract(win, sr)
                        if (sample.frames > 0) sim = VoiceProfileCalc.similarity(sample, profile)
                    }
                    if (BargeInGate.shouldInterrupt(
                            loudStreak = streak,
                            db = db,
                            thresholdDb = th,
                            hasProfile = profile != null,
                            speakerSimilarity = sim,
                            mediaActive = mediaActive,
                            noiseFloorDb = noiseFloor,
                            speakerPlaying = true,
                            elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                        )
                    ) {
                        running = false
                        withContext(Dispatchers.Main) { runCatching { onBargeIn() } }
                        break
                    }
                }
            } finally {
                runCatching { aec?.release() }
                runCatching { ns?.release() }
                runCatching { agc?.release() }
                runCatching { rec.stop() }
                runCatching { rec.release() }
                running = false
            }
        }
    }

    fun stop() {
        running = false
        job?.cancel()
        job = null
    }
}
