package com.nexus.agent.voice

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.InlineCommandParser
import com.nexus.agent.agent.Role
import com.nexus.agent.data.CrashLog
import com.nexus.agent.data.Settings
import com.nexus.agent.ui.FloatingVoiceActivity
import com.nexus.agent.ui.MainActivity
import com.nexus.agent.ui.Mood
import com.nexus.agent.ui.SpeakingMood
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * 1.0.41 — 상시 마이크 대기(무음 절전모드) 순수 로직 (단위 테스트 대상).
 *
 *  - 평소에는 200ms 간격으로 음압(dB)만 확인하고 녹음·분석을 하지 않는다 (절전).
 *  - 설정 데시벨([com.nexus.agent.data.Settings.wakeDbThreshold]) 이상의 큰 소리가 나면 그 순간부터 1.2초를 모아
 *    화자 프로필(내 목소리)과 비교한다.
 *  - 내 목소리(또는 프로필 미등록)면 앱을 깨워 바로 음성 명령을 듣는다.
 */
object WakeGate {
    const val SAMPLE_RATE = 16000
    const val POLL_MS = 200L
    const val CAPTURE_MS = 1200L
    /** 1.0.65 — 화자 비교 기준을 0.62 → 0.50 으로 완화해 작은 목소리·짧은 발화도 내 목소리로 잡는다 */
    const val MIN_SIMILARITY = 0.50f
    /** 1.0.78 — 짧은 첫 마디(0.3초) 조각용 화자 기준: 0.50 → 0.35 로 완화해 작은 목소리를 타인으로 오판하지 않는다 */
    const val SHORT_SPEAKER_THRESHOLD = 0.35f
    const val COOLDOWN_MS = 6_000L
    /** 1.0.65 — 호출어 확인용 1회 음성인식 최대 대기 (2.8초는 "헤이 녹스" 중간에 끊겨 4.2초로 늘림) */
    const val WAKE_WORD_LISTEN_TIMEOUT_MS = 4_200L
    /** 1.0.56 — 호출어가 아니었을 때 잠깐 쉬었다가 절전 감시로 돌아가는 간격 */
    const val NON_WAKE_COOLDOWN_MS = 900L
    /** 1.0.79 — 미디어(영상·음악) 재생 중(isMusicActive) 목소리 프로필이 없을 때 문턱 가산 dB (영상 소리 자체 오작동 방지) */
    const val MEDIA_DB_MARGIN = 10.0
    /** 1.0.79 — 미디어 재생 중 호출어 템플릿이 맞지 않았을 때 다음 감지까지 잠깐 쉬는 간격 */
    const val MEDIA_NON_WAKE_COOLDOWN_MS = 400L
    /** 1.0.65 — 호출어 경로에서 1.2초를 다 녹음하지 않고 지속음만 짧게 확인하는 시간 (0.25~0.35초) */
    const val SHORT_CONFIRM_MS = 300L
    /** 1.0.65 — 짧은 조각에서 화자 비교에 유효(발화) 프레임이 이만큼은 있어야 판단한다 */
    const val MIN_SHORT_FRAMES = 2
    /** 16-bit PCM 조각의 음압 dB (0~96 스케일 · 조용한 방 ~35, 보통 말소리 ~65~75) */
    const val DB_SCALE_MAX = 96.0

    // ─────────── 1.0.71 — 자동 dB 감도 (주변 소음 적응형 · 1.0.83 무음·잡음 오작동 차단 · 1.0.98 큰 소리 오작동 차단) ───────────
    /**
     * 1.0.83 — 자동 감도 마진: 주변 소음 EMA 보다 이만큼 커지면 깨운다 (6.5 → 9.0: 조용한 방의 일상 소음 30~35dB 차단).
     * 1.0.98 — 9.0 → 11.0: 웃음·기침·웅성거림 같은 큰 소리에 덜 민감하게 한다. 기본 주변 소음(NOISE_FLOOR_DEFAULT 31.0) + 11.0 = 42 = MIN_WAKE_DB.
     */
    const val AUTO_MARGIN_DB = 11.0f
    /** [AUTO_MARGIN_DB] 의 Double 별칭 (기존 코드·테스트 호환) */
    const val AUTO_DB_OFFSET = 11.0
    /** 자동 기준 최소·최대 (1.0.83 — 하한 28 → 36dB · 1.0.98 — 하한 36 → 42dB: 실생활 잡음·큰 소리에 덜 민감하게) */
    const val MIN_WAKE_DB = 42.0
    const val AUTO_DB_MIN = MIN_WAKE_DB
    /** 1.0.98 — 자동 기준 최대 54 → 58dB (하한 상향에 맞춰 시끄러운 곳의 여유도 올림) */
    const val AUTO_DB_MAX = 58.0
    /** 주변 소음 지수이동평균 가중치 */
    const val NOISE_FLOOR_ALPHA = 0.2
    /** 첫 샘플 전 기본 주변 소음 (1.0.83 — 27.5 → 31.0dB: 자동 감도 첫 기준 31+9=40dB = WAKE_DB_DEFAULT) */
    const val NOISE_FLOOR_DEFAULT = 31.0

    // ─────────── 1.0.81 — 호출어 감도 자동 보정 (성공/오작동 피드백) ───────────
    /** 보정 오프셋 안전 범위 (dB): 이 범위를 벗어나지 않는다 */
    const val CALIBRATION_OFFSET_MIN = -6f
    const val CALIBRATION_OFFSET_MAX = 8f
    /** 보정 후 최종 문턱 안전 범위 (dB) — 1.0.84: 하한 30 → 36(= MIN_WAKE_DB) · 1.0.98: 하한 36 → 42(= MIN_WAKE_DB). 자동 보정이 문턱을 42 밑으로 깎아 내리지 못한다 */
    const val CALIBRATED_DB_MIN = 42
    const val CALIBRATED_DB_MAX = 58
    /** 호출어가 SpeechRecognizer 로 확인됐을 때 내리는 폭 (문턱 근처 −1.0 · 여유 있을 때 −0.5) */
    const val CALIBRATION_SUCCESS_STEP = -1.0f
    const val CALIBRATION_SUCCESS_FAR_STEP = -0.5f
    /** 문턱을 넘어 인식기를 열었는데 NO_MATCH·비호출어가 연속 [CALIBRATION_MISFIRE_STREAK]회 이상일 때 올리는 폭 */
    const val CALIBRATION_MISFIRE_STEP = 1.5f
    const val CALIBRATION_MISFIRE_STREAK = 3
    /** "문턱 근처" 로 보는 여유 (dB) */
    const val CALIBRATION_NEAR_DB = 8.0

    /** 자동 보정 피드백 종류 */
    enum class WakeCalibration { NONE, CONFIRMED, MISS }

    fun clampCalibrationOffset(v: Float): Float =
        if (v.isNaN()) 0f else v.coerceIn(CALIBRATION_OFFSET_MIN, CALIBRATION_OFFSET_MAX)

    /**
     * 1.0.81 — 호출어 인식 성공/오작동 피드백으로 dB 문턱 오프셋을 자동 보정한다.
     *  - [WakeCalibration.CONFIRMED]: SpeechRecognizer 가 실제 호출어를 확인함 → 문턱 근처(−1.0) / 여유 있을 때(−0.5) 낮춰 다음엔 더 잘 깨운다.
     *  - [WakeCalibration.MISS]: 문턱을 넘어 인식기를 열었는데 NO_MATCH·비호출어가 연속 3회 이상 → +1.5 올려 잡음 오작동을 줄인다.
     *  - 결과는 항상 [CALIBRATION_OFFSET_MIN]..[CALIBRATION_OFFSET_MAX] 로 클램프한다.
     */
    fun autoCalibrateThreshold(
        offsetDb: Float,
        event: WakeCalibration,
        misfireStreak: Int = 0,
        db: Double = 0.0,
        thresholdDb: Int = 0,
    ): Float {
        val cur = clampCalibrationOffset(offsetDb)
        return when (event) {
            WakeCalibration.NONE -> cur
            WakeCalibration.CONFIRMED ->
                clampCalibrationOffset(cur + if (db <= thresholdDb + CALIBRATION_NEAR_DB) CALIBRATION_SUCCESS_STEP else CALIBRATION_SUCCESS_FAR_STEP)
            WakeCalibration.MISS ->
                if (misfireStreak >= CALIBRATION_MISFIRE_STREAK) clampCalibrationOffset(cur + CALIBRATION_MISFIRE_STEP) else cur
        }
    }

    /** 보정 오프셋을 최종 문턱에 반영 (1.0.84 — 안전 범위 36..58dB: 오프셋이 0 이어도 36 미만으로 내려가지 않는다) */
    fun applyCalibration(thresholdDb: Int, calibrationOffsetDb: Float): Int {
        val off = if (calibrationOffsetDb.isNaN()) 0f else calibrationOffsetDb
        return (thresholdDb + off.toDouble().let { kotlin.math.round(it).toInt() }).coerceIn(CALIBRATED_DB_MIN, CALIBRATED_DB_MAX)
    }

    /** 1.0.81 — 보정 오프셋까지 반영한 실제 문턱 dB (자동 감도 + 미디어 마진 + 자동 보정) */
    fun effectiveThresholdDb(
        noiseFloorDb: Double?, fixedDb: Int, auto: Boolean, mediaActive: Boolean, hasProfile: Boolean,
        calibrationOffsetDb: Float = 0f,
    ): Int = applyCalibration(mediaThresholdDb(effectiveThresholdDb(noiseFloorDb, fixedDb, auto), mediaActive, hasProfile), calibrationOffsetDb)

    /** 조용한 샘플로 주변 소음(EMA)을 갱신한다 */
    fun updateNoiseFloor(current: Double?, db: Double, alpha: Double = NOISE_FLOOR_ALPHA): Double =
        if (current == null) db.coerceIn(0.0, DB_SCALE_MAX)
        else (current + alpha * (db - current)).coerceIn(0.0, DB_SCALE_MAX)

    /**
     * 1.0.71 — 실제 깨우기 기준 dB.
     *  - 자동 감도가 켜져 있으면 주변 소음 + [AUTO_DB_OFFSET] dB 를 [AUTO_DB_MIN]~[AUTO_DB_MAX] 로 클램프해 쓴다.
     *  - 꺼져 있으면 사용자가 고른 고정 [fixedDb] 를 그대로 쓴다.
     * 1.0.79 — 자동 감도 범위 30~52 → 32~54dB (평소 말투 38dB 기준에 맞춤).
     */
    fun effectiveThresholdDb(noiseFloorDb: Double?, fixedDb: Int, auto: Boolean): Int {
        if (!auto) return fixedDb
        val floor = noiseFloorDb ?: NOISE_FLOOR_DEFAULT
        return (floor + AUTO_DB_OFFSET).coerceIn(AUTO_DB_MIN, AUTO_DB_MAX).toInt()
    }

    /**
     * 1.0.79 — 미디어(영상·음악) 재생 중 보호.
     *  - 영상/음악이 재생 중(isMusicActive)일 때는 스피커에서 나오는 영상 소리 때문에 SpeechRecognizer 확인 창을
     *    절대 열지 않는다 (열 때마다 영상이 멈춤).
     *  - 화자 프로필·호출어 템플릿이 있고 화자 유사도 + 호출어 템플릿([fastWakeAllowed])이 모두 충족될 때만 깨운다.
     *  - 재생 중이 아니면 기존 경로를 그대로 허용한다.
     */
    fun mediaWakeAllowed(mediaActive: Boolean, hasProfile: Boolean, hasWakeTemplate: Boolean, fastWake: Boolean): Boolean =
        !mediaActive || (hasProfile && hasWakeTemplate && fastWake)

    /**
     * 1.0.79 — 미디어 재생 중이고 목소리 프로필이 없으면 문턱을 [MEDIA_DB_MARGIN] dB 올려
     *          영상 소리 자체에 반응하지 않게 한다.
     */
    fun applyMediaMargin(thresholdDb: Int, mediaActive: Boolean, hasProfile: Boolean): Int =
        if (mediaActive && !hasProfile) (thresholdDb + MEDIA_DB_MARGIN.toInt()).coerceAtMost(DB_SCALE_MAX.toInt()) else thresholdDb

    /** 1.0.79 — 실제 문턱 dB (미디어 재생 중 · 프로필 없음이면 +10dB 가산) */
    fun effectiveThresholdDb(noiseFloorDb: Double?, fixedDb: Int, auto: Boolean, mediaActive: Boolean, hasProfile: Boolean): Int =
        applyMediaMargin(effectiveThresholdDb(noiseFloorDb, fixedDb, auto), mediaActive, hasProfile)

    // ─────────── 1.0.82 — 배경 음악·소음 속 목소리 보호 (isMusicActive + 화자 프로필) ───────────
    /**
     * 1.0.82 — 배경 음악 재생 중 내 목소리 프로필이 있을 때 문턱에서 빼 주는 여유(dB).
     * 음악에 덮여 평소보다 4dB쯤 작게 들리는 목소리 피크도 분석 대상에 넣는다(하한 [MIN_WAKE_DB]).
     */
    const val MEDIA_PROFILE_DB_RELIEF = 4.0
    /** 1.0.82 — 배경 음악 중 화자 매칭 완화 마진: 통과 기준에서 0.04 낮춘다 (1.0.83: 0.62 → 0.58) */
    const val MEDIA_SPEAKER_MARGIN = 0.04f
    /** 1.0.82 — 배경 음악 중 호출어 템플릿 매칭 완화 마진: 통과 기준에서 0.06 낮춘다 (1.0.83: 0.83 → 0.77) */
    const val MEDIA_TEMPLATE_MARGIN = 0.06f
    /** 1.0.82 — 배경 음악 중에는 유성음(피치 있는 발화) 프레임을 5개 이상 요구해 음악·타악기 오작동을 막는다 */
    const val MEDIA_VOICED_MIN_FRAMES = 5

    /** 1.0.82 — 배경 음악 재생 중 화자·호출어 템플릿·유성음 판정 기준 */
    data class MediaMatchPolicy(val speakerThreshold: Float, val templateThreshold: Float, val minVoicedFrames: Int)

    /** 1.0.82 — 배경 음악 재생 중 완화된 매칭 기준(템플릿 −0.06 · 화자 −0.04 · 유성음 5프레임), 평소엔 기존 기준 그대로 */
    fun mediaMatchPolicy(mediaActive: Boolean): MediaMatchPolicy =
        if (mediaActive) MediaMatchPolicy(
            speakerThreshold = FAST_SPEAKER_THRESHOLD - MEDIA_SPEAKER_MARGIN,
            templateThreshold = TEMPLATE_MATCH_THRESHOLD - MEDIA_TEMPLATE_MARGIN,
            minVoicedFrames = MEDIA_VOICED_MIN_FRAMES,
        ) else MediaMatchPolicy(FAST_SPEAKER_THRESHOLD, TEMPLATE_MATCH_THRESHOLD, FAST_WAKE_MIN_FRAMES)

    /**
     * 1.0.82 — 배경 음악 재생 중 문턱.
     *  - 프로필이 있으면 문턱을 [MEDIA_PROFILE_DB_RELIEF] dB 낮춰(하한 [MIN_WAKE_DB]) 음악에 덮인 목소리 피크도 분석한다.
     *    오작동은 유성음 5프레임 + 완화된 화자·템플릿 마진([mediaMatchPolicy])으로 막는다.
     *  - 프로필이 없으면 기존 1.0.79 그대로 [applyMediaMargin] (+10dB) — 음악 소리 자체에 반응하지 않는다.
     */
    fun mediaThresholdDb(thresholdDb: Int, mediaActive: Boolean, hasProfile: Boolean): Int =
        when {
            !mediaActive -> thresholdDb
            hasProfile -> (thresholdDb - MEDIA_PROFILE_DB_RELIEF.toInt()).coerceAtLeast(MIN_WAKE_DB.toInt())
            else -> applyMediaMargin(thresholdDb, mediaActive, hasProfile)
        }

    /**
     * 1.0.82 — 배경 음악 재생 중 유효 유성음 프레임 수 = 발화 프레임과 피치 있는 유성음 프레임 중 작은 값.
     * 음악 반주·타악기처럼 음정 없는 소리만으로는 호출어 템플릿 판정에 이르지 못하게 한다.
     */
    fun mediaVoicedFrames(speechFrames: Int, voicedFrames: Int): Int = minOf(speechFrames, voicedFrames)

    /**
     * 1.0.82 — 배경 음악 재생 중에도 주변 소음(음악 크기) 바닥을 학습해 문턱을 음악에 맞춘다.
     * 노래가 60dB로 깔려도 noiseFloor 가 그 높이까지 올라가야 목소리 피크(70dB+)만 분석 대상이 된다.
     */
    fun learnMediaNoiseFloor(noiseFloorDb: Double?, db: Double): Double = updateNoiseFloor(noiseFloorDb, db)

    /** 1.0.56 — 상시 대기 알림 문구 (호출어 설정 반영) */
    fun notificationText(thresholdDb: Int, wakeWordEnabled: Boolean, wakeWord: String): String {
        val word = WakeWordMatcher.effectiveWakeWord(wakeWord)
        return if (wakeWordEnabled) "호출어 '$word' 부르면 바로 듣고 답해요 · ${thresholdDb}dB 이상 반응"
        else "조용할 땐 절전 대기 · ${thresholdDb}dB 이상 말하면 바로 듣고 답해요"
    }

    fun dbOf(samples: ShortArray, from: Int = 0, to: Int = samples.size): Double {
        val end = to.coerceAtMost(samples.size)
        val n = end - from
        if (n <= 0) return 0.0
        var sum = 0.0
        for (i in from until end) {
            val s = samples[i].toDouble()
            sum += s * s
        }
        val rms = sqrt(sum / n)
        if (rms < 1.0) return 0.0
        return (DB_SCALE_MAX + 20.0 * log10(rms / 32767.0)).coerceIn(0.0, DB_SCALE_MAX)
    }

    fun isWake(db: Double, thresholdDb: Int): Boolean = db >= thresholdDb

    /** 등록된 프로필이 없으면 바로 내 목소리로 간주하고, 있으면 유사도가 기준 이상일 때만 연다 */
    fun speakerMatches(similarity: Float?, hasProfile: Boolean, threshold: Float = MIN_SIMILARITY): Boolean =
        !hasProfile || (similarity != null && similarity >= threshold)

    /**
     * 1.0.65 — 짧은 발화 조각(0.3초)에서의 화자 판정.
     *  - 프로필이 없으면 통과.
     *  - 유효 프레임이 [MIN_SHORT_FRAMES] 보다 적어 판단할 근거가 없으면 막지 않고 호출어 인식기에 맡긴다.
     *  - 유효 프레임이 잡혔는데 유사도가 기준 미만이면 타인 목소리로 보고 막는다.
     */
    fun shortSpeakerMatches(similarity: Float?, hasProfile: Boolean, validFrames: Int, threshold: Float = SHORT_SPEAKER_THRESHOLD): Boolean =
        !hasProfile || validFrames < MIN_SHORT_FRAMES || (similarity != null && similarity >= threshold)

    /** 감지 폴링 한 번에 읽을 샘플 수 (200ms) */
    fun pollSamples(sampleRate: Int = SAMPLE_RATE, pollMs: Long = POLL_MS): Int =
        (sampleRate * pollMs / 1000L).toInt().coerceAtLeast(160)

    /** 화자 분석용으로 모을 샘플 수 (1.2초) */
    fun captureSamples(sampleRate: Int = SAMPLE_RATE, captureMs: Long = CAPTURE_MS): Int =
        (sampleRate * captureMs / 1000L).toInt().coerceAtLeast(1600)

    /** 1.0.65 — 호출어 경로에서 지속음을 짧게 확인할 샘플 수 (0.3초 = 4800) */
    fun shortConfirmSamples(sampleRate: Int = SAMPLE_RATE, confirmMs: Long = SHORT_CONFIRM_MS): Int =
        (sampleRate * confirmMs / 1000L).toInt().coerceAtLeast(1600)

    // ─────────── 1.0.67 — 상시 링버퍼 · 호출어 템플릿 즉시 깨우기 · 진단 ───────────

    /** 상시 링버퍼에 보관하는 최근 오디오 길이 (1.8초) */
    const val RING_BUFFER_MS = 1800L
    /** 큰 소리 감지 순간의 직전 오디오 (0.5초) */
    const val PRE_TRIGGER_MS = 500L
    /** 큰 소리 감지 후 이어서 모으는 오디오 (1.0초) */
    const val POST_TRIGGER_MS = 1000L
    /**
     * 1.0.67 — 호출어 음향 템플릿 매칭 기준 (1.0.71 — 0.88 엄격화 · 1.0.81 — 0.76 현실화 · 1.0.83 — 0.83 재강화).
     * 1.0.82에서 0.76 으로 낮춘 탓에 아무 말 없는 방 소음(NO_MATCH)도 "헤이 녹스"로 오인해 깨웠다 → 0.83 으로 올린다.
     * 화자 유사도(0.62) + 유효 프레임(6+) 가드를 함께 요구해 잡음 오작동은 막는다.
     */
    const val TEMPLATE_MATCH_THRESHOLD = 0.83f
    /** 1.0.71 — 폴백 빠른 깨우기의 화자 기준 (일반 MIN_SIMILARITY 보다 엄격 · 1.0.83 — 0.55 → 0.62) */
    const val FAST_SPEAKER_THRESHOLD = 0.62f
    /** 1.0.71 — 폴백 빠른 깨우기에 필요한 최소 유효 유성음 프레임 수 (1.0.83 — 3 → 6: 단발성 충격음·잡음 차단) */
    const val FAST_WAKE_MIN_FRAMES = 6
    /** 1.0.72 — 상시 녹음기에서 연속으로 이만큼 실패하면(드라이버 먹통 등) 녹음기를 놓고 다시 연다 */
    const val MAX_DEAD_READS = 10

    fun ringSamples(sampleRate: Int = SAMPLE_RATE, ringMs: Long = RING_BUFFER_MS): Int =
        (sampleRate * ringMs / 1000L).toInt().coerceAtLeast(1600)

    fun preTriggerSamples(sampleRate: Int = SAMPLE_RATE, preMs: Long = PRE_TRIGGER_MS): Int =
        (sampleRate * preMs / 1000L).toInt().coerceAtLeast(400)

    fun postTriggerSamples(sampleRate: Int = SAMPLE_RATE, postMs: Long = POST_TRIGGER_MS): Int =
        (sampleRate * postMs / 1000L).toInt().coerceAtLeast(800)

    /**
     * 1.0.67 — 1차 빠른 깨우기 판정 (SpeechRecognizer 없이 · 화면 꺼짐·백그라운드에서도 동작).
     * 1.0.71 — 소리만으로 깨우지 않도록 대폭 엄격해졌다. 이 판정은 SpeechRecognizer 가 실제 호출어 텍스트를
     *  확인하지 못했을 때(인식기 사용 불가·실패)의 **제한적 폴백으로만** 쓰인다.
     * 1.0.78 — SpeechRecognizer 없이도 화면 꺼짐·백그라운드에서 동작하는 온디바이스 폴백 기준.
     * 1.0.83 — 화자 유사도 ≥ 0.62, 호출어 템플릿 유사도 ≥ 0.83, 유효 유성음 프레임 ≥ 6 일 때만 true.
     */
    fun fastWakeAllowed(
        speakerSimilarity: Float?,
        templateSimilarity: Float?,
        hasProfile: Boolean,
        validFrames: Int = FAST_WAKE_MIN_FRAMES,
        speakerThreshold: Float = FAST_SPEAKER_THRESHOLD,
        templateThreshold: Float = TEMPLATE_MATCH_THRESHOLD,
        minFrames: Int = FAST_WAKE_MIN_FRAMES,
    ): Boolean =
        hasProfile && validFrames >= minFrames &&
            speakerSimilarity != null && speakerSimilarity >= speakerThreshold &&
            templateSimilarity != null && templateSimilarity >= templateThreshold

    // ─────────── 1.0.84 — "음성인식 안 했는데도 깨는" 오작동 완전 차단 ───────────
    /** 1.0.84 — 인식기가 인식 자체를 못 한 오류일 때만 허용하는 엄격한 온디바이스 폴백 기준 (템플릿 0.88+ · 화자 0.65+ · 유효 프레임 7+) */
    const val FALLBACK_TEMPLATE_THRESHOLD = 0.88f
    const val FALLBACK_SPEAKER_THRESHOLD = 0.65f
    const val FALLBACK_MIN_FRAMES = 7
    /** 1.0.98 — 순간 피크(박수·쿵·문 닫힘)를 거르기 위해 문턱 초과가 연속으로 이어져야 하는 폴링 프레임 수 (200ms × 2 = 0.4초) */
    const val WAKE_CONFIRM_FRAMES = 2
    /** 1.0.98 — 연속 확인에 필요한 최소 지속 시간 (ms) */
    const val WAKE_CONFIRM_MS = POLL_MS * WAKE_CONFIRM_FRAMES
    /** 1.0.83 — 호출어 OFF 경로에서 깨우기 전에 요구하는 최소 유성음(피치 있는 발화) 프레임 수 (1.0.98 — 4 → 8: 큰 소리·웃음만으로 깨지 않게) */
    const val OFF_PATH_VOICED_MIN_FRAMES = 8
    /** 1.0.98 — 호출어 OFF 경로에서 내 목소리로 인정하는 최소 화자 유사도 (기본 0.50 → 0.62 보수화) */
    const val OFF_PATH_SPEAKER_THRESHOLD = 0.62f

    /** 1.0.98 — 문턱 초과 연속 프레임 수 갱신 (문턱 미만이면 0으로 초기화) */
    fun nextAboveStreak(prev: Int, loud: Boolean): Int = if (loud) prev + 1 else 0

    /** 1.0.98 — 순간 피크가 아니라 [requiredFrames] 폴링 프레임 연속으로 문턱을 넘었는가 (기본 2프레임 = 0.4초 지속) */
    fun sustainedWake(aboveStreak: Int, requiredFrames: Int = WAKE_CONFIRM_FRAMES): Boolean =
        requiredFrames <= 1 || aboveStreak >= requiredFrames

    /** 1.0.98 — 호출어 OFF 경로 화자 판정: 기본 0.50 보다 보수적인 [OFF_PATH_SPEAKER_THRESHOLD] 0.62 이상만 내 목소리로 본다 */
    fun offPathSpeakerAllowed(similarity: Float?): Boolean = similarity != null && similarity >= OFF_PATH_SPEAKER_THRESHOLD

    /**
     * 1.0.84 — SpeechRecognizer 가 "인식 자체를 할 수 없는" 오류인가 (네트워크·오프라인·서버).
     *  - ERROR_NO_MATCH · ERROR_SPEECH_TIMEOUT 은 인식기가 실제로 동작한 것이므로 여기에 넣지 않는다 → 절대 폴백으로 깨우지 않는다.
     * 1.0.98 — ERROR_RECOGNIZER_BUSY · ERROR_CLIENT · ERROR_AUDIO 같은 일시 오류는 인식기 사용 불가로 보지 않는다 → strictFallbackOk 로 깨우지 않는다.
     */
    fun isRecognizerUnavailableError(error: Int): Boolean = when (error) {
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER -> true
        else -> false
    }

    /**
     * 1.0.84 — "음성인식기가 '헤이 녹스'를 못 들었으면 절대 깨우지 않는다".
     *  - [recognizerUnavailable] 은 인식기가 네트워크/오프라인/서버/바쁨 등으로 인식 자체를 못 했을 때만 true 다.
     *    NO_MATCH · 다른 문장 인식 · 타임아웃처럼 인식기가 실제로 동작한 경우에는 false 라 폴백으로 깨우지 않는다.
     *  - 예외적으로 허용하는 경우에도 템플릿 0.88+ · 화자 0.65+ · 유효 프레임 7+ 를 모두 만족해야 한다.
     */
    fun recognizerFallbackAllowed(
        recognizerUnavailable: Boolean,
        speakerSimilarity: Float?,
        templateSimilarity: Float?,
        validFrames: Int,
    ): Boolean = recognizerUnavailable && validFrames >= FALLBACK_MIN_FRAMES &&
        speakerSimilarity != null && speakerSimilarity >= FALLBACK_SPEAKER_THRESHOLD &&
        templateSimilarity != null && templateSimilarity >= FALLBACK_TEMPLATE_THRESHOLD

    /** 1.0.83 — 호출어 OFF 경로 유성음 검사: 단순 쿵·문 닫힘·잡음처럼 피치 있는 발화 프레임이 부족하면 깨우지 않는다 (1.0.98 — 8프레임+) */
    fun offPathVoicedAllowed(voicedFrames: Int): Boolean = voicedFrames >= OFF_PATH_VOICED_MIN_FRAMES

    /**
     * 1.0.67 — 템플릿 매칭이 안 됐을 때 SpeechRecognizer 확인으로 넘어갈지 판단한다.
     * 화자가 다른 목소리로 확인된 경우에는 확인도 하지 않고 막는다.
     */
    fun shouldConfirmWithRecognizer(speakerSimilarity: Float?, hasProfile: Boolean, hasWakeTemplate: Boolean): Boolean {
        if (!hasWakeTemplate || !hasProfile) return true
        if (speakerSimilarity == null) return true
        return speakerSimilarity >= MIN_SIMILARITY
    }

    /** 1.0.67 — 빠른 깨우기가 안 된 사유 문구 (진단 표시용) */
    fun fastWakeReason(speakerSimilarity: Float?, templateSimilarity: Float?, hasProfile: Boolean): String = when {
        !hasProfile -> "내 목소리 미등록"
        speakerSimilarity == null -> "화자 유사도를 계산할 발화가 부족해요"
        speakerSimilarity < FAST_SPEAKER_THRESHOLD -> "다른 목소리 (화자 ${(speakerSimilarity * 100).toInt()}%)"
        templateSimilarity == null -> "호출어 구간을 찾지 못했어요"
        templateSimilarity < TEMPLATE_MATCH_THRESHOLD -> "호출어 유사도 부족 (${(templateSimilarity * 100).toInt()}%) / 기준 ${(TEMPLATE_MATCH_THRESHOLD * 100).toInt()}%"
        else -> "호출어 템플릿 일치"
    }
}

/**
 * 1.0.82 — 배경 음악·주변 소음·스피커 에코 억제를 위한 AudioRecord 소스·하드웨어 이펙트 선택 (순수 로직 · 단위 테스트 대상).
 *
 *  - 기기에서 가능한 NoiseSuppressor(노이즈 억제) · AcousticEchoCanceler(에코 제거) · AutomaticGainControl(자동 게인)을
 *    AudioRecord 세션에 붙여 배경 음악·주변 소음·기기 스피커 소리를 깎는다.
 *  - 에코 제거·노이즈 억제가 가능한 기기는 통화용 음성처리가 붙는 VOICE_COMMUNICATION 을 먼저 열고, 아니면
 *    VOICE_RECOGNITION 을 먼저 연다. 통화 소스에서 이펙트가 하나도 안 붙으면 음성인식 소스로 다시 시도한다.
 */
object VoiceAudioPolicy {
    const val EFFECT_NOISE_SUPPRESSOR = "NoiseSuppressor"
    const val EFFECT_ECHO_CANCELER = "AcousticEchoCanceler"
    const val EFFECT_AUTO_GAIN = "AutomaticGainControl"

    /**
     * 열어 볼 AudioRecord 소스 종류.
     * 1.0.85 — "녹스 깐 이후로 자꾸 유튜브가 멈추는데": 대기 감시에서는 VOICE_COMMUNICATION 을 절대 쓰지 않는다.
     * 삼성 One UI 가 VOICE_COMMUNICATION 녹음을 통화 상태로 오인해 유튜브·음악을 일시정지시켰다.
     */
    enum class Source { VOICE_RECOGNITION, MIC }

    /** 기기에서 가능한 이펙트를 켤 순서: 노이즈 억제 → 에코 제거 → 자동 게인 */
    fun effectsToEnable(nsAvailable: Boolean, aecAvailable: Boolean, agcAvailable: Boolean): List<String> = buildList {
        if (nsAvailable) add(EFFECT_NOISE_SUPPRESSOR)
        if (aecAvailable) add(EFFECT_ECHO_CANCELER)
        if (agcAvailable) add(EFFECT_AUTO_GAIN)
    }

    /**
     * 소스 우선순위: 언제나 VOICE_RECOGNITION 우선, 실패하면 MIC 폴백.
     * 1.0.85 — VOICE_COMMUNICATION 은 대기 감시에서 완전히 제외한다 (통화 중에만 쓰는 소스).
     */
    @Suppress("UNUSED_PARAMETER")
    fun sourceOrder(aecAvailable: Boolean = false, nsAvailable: Boolean = false): List<Source> =
        listOf(Source.VOICE_RECOGNITION, Source.MIC)

    /** 1.0.85 — 대기 감시 루프가 마이크(AudioRecord)를 열어도 되는가: 상시 마이크가 켜져 있을 때만 (플로팅 버튼만으로는 절대 안 연다) */
    fun canOpenWakeMic(alwaysOnVoice: Boolean, floatingButtonEnabled: Boolean): Boolean = alwaysOnVoice

    /** 세션에 실제로 켜진 이펙트가 하나라도 있으면 음성처리가 붙은 것으로 본다 */
    fun voiceProcessingAttached(attached: List<String>): Boolean = attached.isNotEmpty()

    /** 진단용 요약 */
    fun describe(attached: List<String>): String = if (attached.isEmpty()) "이펙트 없음" else attached.joinToString("+")
}

/**
 * 1.0.82 — "마이크 상시말고 영원히 켜": 화면 꺼짐·절전·백그라운드·최근 앱 스와이프(onTaskRemoved)·재부팅에서도
 * 상시 마이크 서비스를 끊김 없이 유지하기 위한 순수 판정 로직 (단위 테스트 대상).
 */
object AlwaysOnKeep {
    /** 부분 wake lock 1회 타임아웃(30분) — 루프가 15분마다 갱신해 OS 배터리 보호와 공존하며 영구 유지 */
    const val WAKE_LOCK_TIMEOUT_MS = 30 * 60_000L
    const val WAKE_LOCK_REFRESH_MS = 15 * 60_000L
    /** 서비스 감시(watchdog) 주기와 대기 루프 정지 판정 시간 */
    const val WATCHDOG_INTERVAL_MS = 15_000L
    const val WATCHDOG_STALL_MS = 20_000L

    /** 최근 앱 스와이프(onTaskRemoved) 뒤에도 서비스를 유지해야 하는지 (상시 마이크+권한 또는 플로팅 버튼) */
    fun shouldKeepAfterTaskRemoved(alwaysOnVoice: Boolean, floatingCallButton: Boolean, micGranted: Boolean): Boolean =
        (alwaysOnVoice && micGranted) || floatingCallButton

    /** 부팅·업데이트(BootReceiver) 뒤 서비스를 자동 복구해야 하는지 */
    fun shouldRestoreOnBoot(alwaysOnVoice: Boolean, floatingCallButton: Boolean, micGranted: Boolean): Boolean =
        (alwaysOnVoice && micGranted) || floatingCallButton

    /** 부분 wake lock 갱신이 필요한지 (미획득 또는 갱신 주기 경과) */
    fun wakeLockNeedsRenewal(held: Boolean, sinceAcquireMs: Long, refreshMs: Long = WAKE_LOCK_REFRESH_MS): Boolean =
        !held || sinceAcquireMs >= refreshMs

    /**
     * 대기 루프가 AudioRecord 를 놓아야(마이크를 SpeechRecognizer 에게 양보해야) 하는지.
     *  - SpeechRecognizer 가 듣는 중(MainActivity.listeningActive · 앱 통화 voiceCallActive) 또는 서비스 연속 통화 중(callActive) 일 때만.
     *  - AI 가 말하는 중·에이전트 작업 중·평소 대기에서는 녹음기를 그대로 유지한다(마이크 꺼짐 깜빡임 없음).
     */
    fun shouldYieldMicrophone(listeningActive: Boolean, voiceCallActive: Boolean, callActive: Boolean): Boolean =
        listeningActive || voiceCallActive || callActive

    /** 대기 루프가 [stallMs] 이상 폴링을 못 했으면 멈춘 것으로 본다 */
    fun loopStalled(loopActive: Boolean, sinceLastTickMs: Long, stallMs: Long = WATCHDOG_STALL_MS): Boolean =
        loopActive && sinceLastTickMs >= stallMs

    /** 워치독이 루프를 다시 켜야 하는지 (꺼졌거나 멈췄거나) */
    fun shouldRestartLoop(loopActive: Boolean, sinceLastTickMs: Long): Boolean =
        !loopActive || loopStalled(loopActive, sinceLastTickMs)
}

/**
 * 1.0.41 — 상시 음성 대기 포그라운드 서비스.
 *  - 포그라운드 알림을 띄우고 저전력 루프를 돈다.
 *  - 큰 소리 → 1.2초 캡처 → 화자 프로필 대조 → 통과 시 MainActivity 를 깨워 즉시 듣기 시작.
 *
 * 1.0.52 — OS 강제 종료 경로 제거:
 *  - 앱이 화면에 보일 때만 startService() 로 시작한다 ("제때 startForeground() 안 부르면 종료" 규칙이 없는 경로).
 *  - 외부 stopService() 를 없앴다. [stop] 은 실행 중인 인스턴스에게 스스로 내려가라고 알리기만 한다.
 *  - onStartCommand 는 어떤 경우에도 startForeground() 를 먼저 부르고, 실패하면 마이크 루프를 돌리지 않고 내려간다.
 *  - START_NOT_STICKY: OS 가 백그라운드에서 되살리면 마이크 타입 포그라운드가 금지돼 죽으므로, 다음에 앱을 열 때 다시 켠다.
 */
class AlwaysOnVoiceService : Service() {

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, t ->
            runCatching { CrashLog.write(filesDir, CrashLog.format("voice", t)) }
        },
    )
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastStartId = 0
    private var loopJob: Job? = null
    @Volatile private var recorder: AudioRecord? = null
    /** 1.0.56 — 화면이 꺼져도 호출어 감시 루프가 멈추지 않게 하는 부분 wake lock */
    private var partialWakeLock: PowerManager.WakeLock? = null
    /** 1.0.82 — 최근 부분 wake lock 획득 시각 (15분마다 갱신해 영구 유지) */
    private var lastWakeLockAt: Long = 0L
    /** 1.0.82 — 대기 루프가 마지막으로 폴링한 시각 (워치독이 멈춤을 판정) */
    @Volatile private var lastLoopTickAt: Long = 0L
    /** 1.0.82 — 배경 음악·소음·에코 억제 하드웨어 이펙트 (releaseRecorder 에서 함께 해제) */
    private var noiseSuppressor: NoiseSuppressor? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var autoGainControl: AutomaticGainControl? = null

    // ─────────── 1.0.71 — 화면 밖·잠금화면 플로팅 연속 음성통화 ───────────
    /** 진행 중인 연속 음성통화 코루틴 (마이크는 SpeechRecognizer 가 쓰고 runLoop 는 쉰다) */
    @Volatile private var callJob: Job? = null
    @Volatile private var callActive: Boolean = false
    @Volatile private var callPaused: Boolean = false
    @Volatile private var prevVoiceCallActive: Boolean = false
    @Volatile private var listenCancel: (() -> Unit)? = null
    @Volatile private var lastCallEndedAt: Long = 0L
    private var overlay: FloatingVoiceOverlay? = null
    private var floatingActivityTried: Boolean = false
    private var lastRestingEnsureAt: Long = 0L
    /** 1.0.80 — 말 중간 끊기(Barge-in): AI 가 말하는 동안 마이크를 계속 열어 두고 사용자 발화를 감지한다 */
    @Volatile private var bargeInMonitor: BargeInMonitor? = null
    @Volatile private var bargeInterrupted: Boolean = false
    /** 1.0.80 — 2-트랙: 작업처리 AI(백그라운드 워커) 와 완료 결과 큐 */
    @Volatile private var workerJob: Job? = null
    private val taskResults = VoiceTaskResultQueue()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        runningInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 무조건 startForeground() 먼저 — 끄기 요청이든 설정이 꺼져 있든 그 다음에 판단한다
        val foreground = runCatching {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        }.isSuccess
        lastStartId = startId
        val settings = (application as NexusApp).settings
        // 알림의 [끄기] 는 설정까지 꺼야 다음에 앱을 열 때 다시 켜지지 않는다
        if (intent?.action == ACTION_STOP) {
            settings.alwaysOnVoice = false
            settings.floatingCallButton = false
            settings.floatingButtonEnabled = false
        }
        // 1.0.71 — 상시 마이크가 꺼져 있어도 플로팅 호출 버튼만 켜져 있으면 서비스를 유지한다 (마이크는 열지 않음)
        // 1.0.84 — 앱 모양 플로팅 버튼이 켜져 있어도 서비스를 유지한다
        if (!foreground || (!ContinuousVoiceFlow.shouldKeepService(settings.alwaysOnVoice, settings.floatingCallButton) && !settings.floatingButtonEnabled)) {
            shutDown()
            return START_NOT_STICKY
        }
        // 1.0.71 — 플로팅 버튼만 켠 모드(마이크 OFF)에서는 CPU 를 붙잡지 않는다. 상시 마이크 감시 때만 부분 wake lock
        if (settings.alwaysOnVoice) acquirePartialWakeLock()
        // 1.0.72 — 상시 마이크 루프는 예외가 나도 스스로 다시 이어 달린다 (통화·오류 뒤에도 계속 켜 둔다)
        startWakeLoop()
        // 1.0.82 — 영구 유지 워치독: 루프가 꺼지거나 20초 넘게 멈추면 즉시 다시 켜고 wake lock 도 갱신한다
        restartWatchdog()
        // 1.0.56 — 앱을 꺼도(최근 앱 목록에서 스와이프) 상시 대기가 살아 있게 START_STICKY
        return START_STICKY
    }

    /**
     * 1.0.52 — 외부 stopService() 없이 스스로만 내려가고, 1.0.56 부터 최근 앱 목록에서 스와이프해도 유지를 시도한다.
     * 1.0.82 — 최근 앱 스와이프(onTaskRemoved)에서도 상시 마이크 서비스·감시 루프·부분 wake lock·워치독을 즉시 복구한다.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val keep = runCatching {
            val settings = (application as NexusApp).settings
            AlwaysOnKeep.shouldKeepAfterTaskRemoved(settings.alwaysOnVoice, settings.floatingCallButton, micGranted(this)) ||
                settings.floatingButtonEnabled
        }.getOrDefault(false)
        if (keep) {
            // 1.0.82 — 앱 화면이 최근 목록에서 사라져도 절대 멈추지 않게: wake lock 재획득 + 서비스 재시작 요청 + 루프·워치독 복구
            runCatching { (application as NexusApp).settings }.getOrNull()?.let { if (it.alwaysOnVoice) acquirePartialWakeLock() }
            mainHandler.post {
                val started = runCatching { startService(Intent(this, AlwaysOnVoiceService::class.java)) }.isSuccess
                if (!started) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(Intent(this, AlwaysOnVoiceService::class.java))
                        else startService(Intent(this, AlwaysOnVoiceService::class.java))
                    }
                }
                startWakeLoop()
                restartWatchdog()
            }
        }
    }

    /** 스스로 내려간다. 그 사이 새 시작 요청이 들어왔으면 stopSelfResult 가 거절돼 계속 실행된다 */
    private fun shutDown() {
        callActive = false
        callPaused = false
        callJob?.cancel()
        callJob = null
        loopJob?.cancel()
        loopJob = null
        mainHandler.removeCallbacks(watchdog)
        releasePartialWakeLock()
        mainHandler.post {
            runCatching { (application as NexusApp).speaker.stop() }
            runCatching { (application as NexusApp).voiceCallActive = prevVoiceCallActive }
            FloatingVoiceUi.update(ContinuousVoiceFlow.onEnded())
            hideOverlay()
            FloatingVoiceActivity.finishIfOpen()
        }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelfResult(lastStartId)
    }

    /**
     * 1.0.56 — 화면 꺼짐 상태에서도 200ms 절전 감시·음성인식이 잠들지 않게 한다.
     * 1.0.82 — 30분 타임아웃으로 잡고 루프가 15분마다 갱신한다 (OS 배터리 보호와 공존하며 영구 유지).
     */
    private fun acquirePartialWakeLock() {
        val now = SystemClock.elapsedRealtime()
        if (!AlwaysOnKeep.wakeLockNeedsRenewal(partialWakeLock?.isHeld == true, now - lastWakeLockAt)) return
        runCatching {
            partialWakeLock?.let { if (it.isHeld) it.release() }
            val pm = getSystemService(PowerManager::class.java)
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NOX:alwaysOnVoice")
            lock.setReferenceCounted(false)
            lock.acquire(AlwaysOnKeep.WAKE_LOCK_TIMEOUT_MS)
            partialWakeLock = lock
            lastWakeLockAt = now
        }
    }

    private fun releasePartialWakeLock() {
        runCatching { partialWakeLock?.let { if (it.isHeld) it.release() } }
        partialWakeLock = null
    }

    /**
     * 1.0.72 — 상시 마이크 감시 루프를 켜고, 실행 중에 예기치 않은 예외·종료가 나도 다시 이어 붙인다.
     *  - 상시 대기(`alwaysOnVoice`)나 플로팅 버튼 모드가 살아 있는 한 루프를 끝내지 않는다.
     *  - [runLoop] 가 정상 종료하는 유일한 경우는 설정이 꺼졌을 때(`requestStopIfOff`)이므로 그때만 빠진다.
     */
    private fun startWakeLoop() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch {
            lastLoopTickAt = SystemClock.elapsedRealtime()
            while (currentCoroutineContext().isActive) {
                try {
                    runLoop()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    runCatching { CrashLog.write(filesDir, CrashLog.format("voiceLoop", t)) }
                }
                // 여기까지 왔거나 예외로 끊겼다면, 서비스 유지 조건과 마이크 권한을 다시 보고 계속 켜 둔다
                val s = runCatching { (application as NexusApp).settings }.getOrNull() ?: break
                if (!ContinuousVoiceFlow.shouldKeepService(s.alwaysOnVoice, s.floatingCallButton) && !s.floatingButtonEnabled) break
                if (s.alwaysOnVoice && !micGranted(this@AlwaysOnVoiceService)) break
                releaseRecorder()
                delay(WAKE_LOOP_RESTART_DELAY_MS)
            }
        }
    }

    /**
     * 1.0.82 — 영구 유지 워치독. 15초마다 깨어나 ① 상시 마이크면 부분 wake lock 을 갱신하고
     *          ② 대기 루프가 꺼졌거나 20초 넘게 폴링하지 못했으면 놓친 녹음기를 정리한 뒤 루프를 즉시 다시 켠다.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            val s = runCatching { (application as NexusApp).settings }.getOrNull() ?: return
            if (!ContinuousVoiceFlow.shouldKeepService(s.alwaysOnVoice, s.floatingCallButton) && !s.floatingButtonEnabled) return
            if (s.alwaysOnVoice && micGranted(this@AlwaysOnVoiceService)) {
                acquirePartialWakeLock()
                val loopActive = loopJob?.isActive == true
                val sinceTick = SystemClock.elapsedRealtime() - lastLoopTickAt
                if (AlwaysOnKeep.shouldRestartLoop(loopActive, sinceTick)) {
                    runCatching { loopJob?.cancel() }
                    loopJob = null
                    releaseRecorder()
                    startWakeLoop()
                }
            } else if (loopJob?.isActive != true) {
                // 플로팅 호출 버튼만 켜 둔 모드(마이크 OFF)에서도 감시 루프가 꺼졌으면 다시 켜 둔다
                startWakeLoop()
            }
            mainHandler.postDelayed(this, AlwaysOnKeep.WATCHDOG_INTERVAL_MS)
        }
    }

    private fun restartWatchdog() {
        mainHandler.removeCallbacks(watchdog)
        mainHandler.postDelayed(watchdog, AlwaysOnKeep.WATCHDOG_INTERVAL_MS)
    }

    /** 1.0.56 — 잠금화면·화면 꺼짐 상태에서 호출어가 감지되면 잠깐(5초) 화면을 밝힌다 */
    @Suppress("DEPRECATION")
    private fun wakeScreenUpTo(ms: Long = SCREEN_WAKE_MS) {
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            val lock = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "NOX:alwaysOnScreen",
            )
            lock.setReferenceCounted(false)
            lock.acquire(ms)
        }
    }

    private fun requestStopIfOff() {
        mainHandler.post {
            val on = runCatching {
                val s = (application as NexusApp).settings
                if (s.alwaysOnVoice) micGranted(this) else (s.floatingCallButton || s.floatingButtonEnabled)
            }.getOrDefault(false)
            if (!on) shutDown()
        }
    }

    /** 다른 기능(음성 인식·통화)이 마이크를 쓰는 동안에는 녹음기를 놓아 준다 (이펙트도 함께 해제) */
    @Synchronized
    private fun releaseRecorder() {
        releaseVoiceEffects()
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        runCatching { r.release() }
    }

    /** 1.0.82 — 세션에 붙인 NoiseSuppressor · AcousticEchoCanceler · AutomaticGainControl 을 끄고 해제한다 */
    @Synchronized
    private fun releaseVoiceEffects() {
        runCatching { noiseSuppressor?.enabled = false }
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching { echoCanceler?.enabled = false }
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { autoGainControl?.enabled = false }
        runCatching { autoGainControl?.release() }
        autoGainControl = null
    }

    /** 1.0.74 — 앱이 듣기를 시작할 때 감시 루프의 200ms 폴링을 기다리지 않고 상시 AudioRecord 를 즉시 놓는다 */
    fun releaseRecorderNow() {
        releaseRecorder()
    }

    override fun onDestroy() {
        if (runningInstance === this) runningInstance = null
        callActive = false
        callJob?.cancel()
        loopJob?.cancel()
        mainHandler.removeCallbacks(watchdog)
        scope.cancel()
        releaseRecorder()
        releasePartialWakeLock()
        mainHandler.post {
            hideOverlay()
            FloatingVoiceUi.update(ContinuousVoiceFlow.onEnded())
            FloatingVoiceActivity.finishIfOpen()
        }
        super.onDestroy()
    }

    private suspend fun runLoop() {
        val app = application as NexusApp
        val pollLen = WakeGate.pollSamples()
        val shortLen = WakeGate.shortConfirmSamples()
        // 1.0.67 — 최근 1.8초 PCM 을 계속 보관하는 상시 링버퍼 (직전 0.5초 + 직후 1.0초를 잘림 없이 확보)
        val ring = RingBuffer(WakeGate.ringSamples())
        var lastRecorder: AudioRecord? = null
        // 1.0.71 — 조용한 200ms 샘플들의 주변 소음 지수이동평균 (자동 dB 감도)
        var noiseFloorDb: Double? = null
        // 1.0.72 — 마이크가 응답하지 않는 연속 실패 횟수 (이만큼 쌓이면 녹음기를 놓고 다시 연다)
        var deadReads = 0
        // 1.0.81 — 호출어 감도 자동 보정: 인식기를 열었는데 NO_MATCH·비호출어가 연속으로 난 횟수
        var misfireStreak = 0
        // 1.0.98 — 순간 피크(박수·쿵·1프레임 큰 소리)를 거르는 연속 문턱 초과 폴링 프레임 수 (2프레임 = 0.4초 지속돼야 깨움 확인 진행)
        var aboveStreak = 0
        // 1.0.79 — 대기 중 SpeechRecognizer 연속 리스닝 완전 제거: 이제 대기 감시는 오디오 포커스를 건드리지 않는
        //          AudioRecord + 1.8초 RingBuffer 만 돌고, SpeechRecognizer 는 호출어가 확정되어 통화(wakeApp)가
        //          시작된 뒤(listenForCommand)에만 연다.
        while (currentCoroutineContext().isActive) {
            val settings = app.settings
            lastLoopTickAt = SystemClock.elapsedRealtime()
            // 1.0.82 — 영구 유지: 30분 wake lock 이 만료되기 전(15분마다) 루프에서 갱신한다
            if (settings.alwaysOnVoice && AlwaysOnKeep.wakeLockNeedsRenewal(partialWakeLock?.isHeld == true, lastLoopTickAt - lastWakeLockAt)) acquirePartialWakeLock()
            // 1.0.71 — 상시 마이크가 꺼져 있어도 플로팅 호출 버튼만 켜져 있으면 서비스는 유지한다
            if (!ContinuousVoiceFlow.shouldKeepService(settings.alwaysOnVoice, settings.floatingCallButton) && !settings.floatingButtonEnabled) {
                requestStopIfOff()
                return
            }
            // 1.0.71 — 연속 음성통화 중에는 마이크를 SpeechRecognizer 에게 맡기고 감시 루프는 쉰다
            if (ContinuousVoiceFlow.shouldPauseWakeLoop(callActive)) {
                releaseRecorder()
                delay(200L)
                continue
            }
            // 1.0.85 — 채팅 입력창에 타이핑 중이면 타자 소리·주변 소음으로 마이크를 열지 않는다
            //          (타이핑이 끝나거나 전송한 뒤 3초 뒤 자동 복구 — ChatTypingPause.RESUME_DELAY_MS)
            if (ChatTypingPause.shouldPause(chatTypingPaused, chatTypingAt, SystemClock.elapsedRealtime())) {
                releaseRecorder()
                if ((settings.floatingCallButton || settings.floatingButtonEnabled) &&
                    SystemClock.elapsedRealtime() - lastRestingEnsureAt > 1_000L) {
                    ensureRestingOverlay()
                }
                delay(150L)
                continue
            }
            // 1.0.85 — 상시 마이크(alwaysOnVoice)가 꺼져 있으면 플로팅 버튼 때문에 서비스가 살아 있어도
            //          AudioRecord·SpeechRecognizer 를 절대 열지 않는다 (유튜브·음악 재생을 멈추지 않게)
            if (!settings.alwaysOnVoice) {
                releaseRecorder()
                if (settings.floatingCallButton || settings.floatingButtonEnabled) ensureRestingOverlay()
                delay(400L)
                continue
            }
            // 1.0.71 — 플로팅 호출 버튼 모드: 평소엔 마이크를 절대 열지 않고(초록 점 없음) 작은 NOX 버튼만 유지
            if (!ContinuousVoiceFlow.shouldOpenMicAtRest(settings.alwaysOnVoice, settings.floatingCallButton)) {
                releaseRecorder()
                ensureRestingOverlay()
                delay(400L)
                continue
            }
            if (settings.floatingCallButton || settings.floatingButtonEnabled) {
                // 1.0.84 — 200ms 폴링마다 메인 스레드로 post 하지 않게 1초에 한 번만 확인한다
                if (SystemClock.elapsedRealtime() - lastRestingEnsureAt > 1_000L) ensureRestingOverlay()
            } else if (FloatingVoiceUi.state.phase == CaptionPhase.IDLE) hideOverlay()
            // 1.0.81 — 마이크 꺼짐·켜짐 깜빡임 제거:
            //   SpeechRecognizer 가 마이크를 쓰는 동안(앱이 듣는 중·통화 중)에만 AudioRecord 를 놓는다.
            //   AI 가 말하는 중 / 에이전트 작업 중에는 녹음기를 그대로 유지하고, 들어오는 소리만 읽어 버린다.
            if (MainActivity.listeningActive || app.voiceCallActive) {
                releaseRecorder()
                delay(150L)
                continue
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                delay(1500L)
                continue
            }
            val rec = ensureRecorder()
            if (rec == null) {
                delay(1500L)
                continue
            }
            if (rec !== lastRecorder) {
                // 새로 연 마이크 — 이전 마이크 시절의 낡은 오디오가 섞이지 않게 링버퍼를 비운다
                ring.clear()
                lastRecorder = rec
            }
            // 1.0.81 — AI 가 말하는 중 · 에이전트 작업 중: 마이크는 켜 둔 채 소리만 읽어 버린다 (자기 목소리로 깨우지 않게)
            if (app.speaker.speaking.value || app.agent.state.value.running) {
                val drain = ShortArray(pollLen)
                runCatching { rec.read(drain, 0, pollLen) }
                ring.clear()
                delay(60L)
                continue
            }
            // ── 절전 대기: 200ms 음압(dB)만 확인하면서 링버퍼에는 항상 최근 1.8초를 보관 ──
            val poll = ShortArray(pollLen)
            val n = runCatching { rec.read(poll, 0, pollLen) }.getOrDefault(0)
            if (n <= 0) {
                deadReads++
                // 1.0.72 — 통화·음성인식이 마이크를 쓴 직후 드라이버가 먹통이면 read 가 계속 0/음수를 돌려준다.
                //          오래된 녹음기를 붙잡고 영원히 돌지 않고 놓아서 다음 바퀴에 새로 연다.
                if (deadReads >= WakeGate.MAX_DEAD_READS) {
                    releaseRecorder()
                    deadReads = 0
                }
                delay(200L)
                continue
            }
            deadReads = 0
            ring.write(poll, 0, n)
            val db = WakeGate.dbOf(poll, 0, n)
            // 1.0.79 — 미디어/영상 재생 중(isMusicActive) 보호: 영상·음악이 스피커로 나오는 동안에는
            //          SpeechRecognizer 확인 창을 절대 열지 않고(영상 멈춤 원인), 목소리 프로필이 없으면
            //          문턱을 +10dB 올려 영상 소리 자체에 반응하지 않는다.
            val mediaActive = runCatching { getSystemService(AudioManager::class.java)?.isMusicActive == true }.getOrDefault(false)
            val hasProfile = app.voiceProfile.hasProfile()
            // 1.0.78 — 자동 dB 감도: 주변 소음(조용한 샘플 EMA) + 마진 기준 (1.0.83 — 36~54dB · 기본 40dB), 끄면 고정 설정값
            // 1.0.81 — 호출어 감도 자동 보정 오프셋(성공 −1.0 / 연속 3회 실패 +1.5)을 함께 반영한다 (토글 voiceAutoCalibrate)
            val calibrationOffsetDb = if (settings.voiceAutoCalibrate) settings.wakeCalibrationOffsetDb else 0f
            val thresholdDb = WakeGate.effectiveThresholdDb(
                noiseFloorDb, settings.wakeDbThreshold, settings.autoWakeDb,
                mediaActive = mediaActive,
                hasProfile = hasProfile,
                calibrationOffsetDb = calibrationOffsetDb,
            )
            // 1.0.98 — 1프레임만 큰 소리(박수·쿵·문 닫힘)에는 반응하지 않고, 문턱을 2프레임 연속(0.4초) 넘었을 때만 깨움 확인을 진행한다
            val loud = WakeGate.isWake(db, thresholdDb)
            aboveStreak = WakeGate.nextAboveStreak(aboveStreak, loud)
            if (!loud) {
                noiseFloorDb = WakeGate.updateNoiseFloor(noiseFloorDb, db)
                continue
            }
            if (!WakeGate.sustainedWake(aboveStreak)) continue
            // 지속 확인을 마쳤으니 다음 감지는 다시 2프레임부터 확인한다
            aboveStreak = 0

            if (settings.wakeWordEnabled) {
                val profile = app.voiceProfile.load()
                // 1.0.79 — 미디어(영상·음악) 재생 중 보호:
                //   · 프로필/호출어 템플릿이 없으면 영상 소리만으로 깨우지 않고 SpeechRecognizer 도 열지 않는다.
                //   · 프로필·템플릿이 있으면 1.8초 RingBuffer 에서 화자 유사도 + 호출어 템플릿(fastWakeAllowed)이
                //     모두 충족될 때만 깨운다 (단순 dB 초과로 인식기 확인 창을 띄우지 않는다).
                if (mediaActive && (profile == null || profile.wakeTemplates.isEmpty())) {
                    // 1.0.82 — 깨우지 못한 배경 음악 소리도 주변 소음 바닥에 반영해 음악 크기에 맞춘 문턱을 유지한다
                    noiseFloorDb = WakeGate.learnMediaNoiseFloor(noiseFloorDb, db)
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            result = WakeDiag.RESULT_OTHER_SPEAKER,
                            reason = "미디어 재생 중 · 목소리 프로필/호출어 템플릿 없음 · 음성인식기 열지 않음",
                        )
                    )
                    delay(WakeGate.MEDIA_NON_WAKE_COOLDOWN_MS)
                    continue
                }
                // 1.0.71 — 평소(미디어 아님)에는 템플릿 일치(templateOk)가 '제한적 폴백 후보'이고,
                //  기본 경로는 반드시 SpeechRecognizer 가 실제로 호출어 텍스트("헤이 녹스")를 들었을 때만 깨운다.
                //  (예전에는 소리만 나면 템플릿만으로 바로 깨워 잡음·기침·주변 말소리에도 켜졌다)
                // 1.0.84 — 인식기가 실제로 동작해 호출어를 못 들었으면(NO_MATCH·다른 문장·타임아웃) templateOk 만으로는
                //          절대 깨우지 않는다. 인식기가 인식 자체를 못 한 오류일 때만 strictFallbackOk(엄격 기준)로 예외 허용.
                var templateOk = false
                // 1.0.84 — 인식기가 인식 자체를 못 한 오류(네트워크·서버·바쁨 등)일 때만 허용하는 엄격한 온디바이스 일치
                //          (템플릿 0.88+ · 화자 0.65+ · 유효 프레임 7+ 를 모두 넘은 경우만)
                var strictFallbackOk = false
                var lastSpeaker: Float? = null
                var lastTemplate: Float? = null
                var postSamples = 0
                if (profile != null && profile.wakeTemplates.isNotEmpty()) {
                    val pre = WakeGate.preTriggerSamples()
                    val postLen = WakeGate.postTriggerSamples()
                    val chunk = ShortArray(pollLen)
                    var post = 0
                    if (mediaActive) {
                        // 1.0.79 — 미디어 재생 중: "헤이 녹스" 전체 구간이 1.8초 RingBuffer 에 모이도록 후속 1.0초를
                        //          모아 한 번에 템플릿·화자를 본다 (영상 소리로 자주 분석하지 않아 CPU 도 아낀다).
                        while (post < postLen && currentCoroutineContext().isActive) {
                            val got = runCatching { rec.read(chunk, 0, minOf(pollLen, postLen - post)) }.getOrDefault(0)
                            if (got <= 0) break
                            ring.write(chunk, 0, got)
                            post += got
                        }
                        postSamples = post
                        val window = ring.snapshotLast(minOf(pre + post, WakeGate.ringSamples()))
                        val sample = VoiceProfileCalc.extract(window, WakeGate.SAMPLE_RATE)
                        // 1.0.82 — 배경 음악 속에서는 피치 있는 유성음(발화) 프레임만 세고, 템플릿 −0.06 · 화자 −0.04 완화 +
                        //          유성음 5프레임 기준으로 판정해 음악에 덜인 목소리도 놓치지 않고 반주·타악기 오작동은 막는다
                        val mediaPolicy = WakeGate.mediaMatchPolicy(mediaActive = true)
                        val voicedFrames = VoiceProfileCalc.voicedFrameCount(window, WakeGate.SAMPLE_RATE)
                        val mediaFrames = WakeGate.mediaVoicedFrames(sample.frames, voicedFrames)
                        lastSpeaker = if (sample.frames > 0) VoiceProfileCalc.similarity(sample, profile) else null
                        lastTemplate = VoiceProfileCalc.templateSimilarity(window, profile)
                        if (WakeGate.fastWakeAllowed(
                                lastSpeaker, lastTemplate, hasProfile = true, validFrames = mediaFrames,
                                speakerThreshold = mediaPolicy.speakerThreshold,
                                templateThreshold = mediaPolicy.templateThreshold,
                                minFrames = mediaPolicy.minVoicedFrames,
                            )
                        ) templateOk = true
                        if (WakeGate.recognizerFallbackAllowed(true, lastSpeaker, lastTemplate, mediaFrames)) strictFallbackOk = true
                    } else {
                        // 1.0.71/1.0.78 — 평소: 호출어 인식기를 빨리 열기 위해 후속 오디오는 200ms 한 조각만 더 모은다
                        val analysisPost = minOf(postLen, pollLen)
                        while (post < analysisPost && currentCoroutineContext().isActive) {
                            val got = runCatching { rec.read(chunk, 0, minOf(pollLen, analysisPost - post)) }.getOrDefault(0)
                            if (got <= 0) break
                            ring.write(chunk, 0, got)
                            post += got
                            val window = ring.snapshotLast(pre + post)
                            val sample = VoiceProfileCalc.extract(window, WakeGate.SAMPLE_RATE)
                            val speaker = if (sample.frames > 0) VoiceProfileCalc.similarity(sample, profile) else null
                            val template = VoiceProfileCalc.templateSimilarity(window, profile)
                            lastSpeaker = speaker
                            lastTemplate = template
                            // 1.0.83 — 온디바이스 기준(템플릿 0.83 · 화자 0.62 · 유효 프레임 6+)을 모두 통과해야 templateOk
                            // 1.0.84 — templateOk 는 이제 '후보'일 뿐이다. 인식기가 호출어를 못 들었으면 깨우지 않는다
                            if (WakeGate.fastWakeAllowed(speaker, template, hasProfile = true, validFrames = sample.frames)) {
                                templateOk = true
                            }
                            if (WakeGate.recognizerFallbackAllowed(true, speaker, template, sample.frames)) strictFallbackOk = true
                        }
                        postSamples = post
                    }
                    // 왜 안 깨웠는지 진단을 남긴다. 다른 목소리로 확실하면(템플릿 후보도 없음) 호출어 인식도 하지 않는다
                    val reason = WakeGate.fastWakeReason(lastSpeaker, lastTemplate, hasProfile = true)
                    if (!WakeGate.shouldConfirmWithRecognizer(lastSpeaker, hasProfile = true, hasWakeTemplate = true) && !templateOk) {
                        WakeDiag.record(
                            WakeDiagnostics(
                                atMillis = System.currentTimeMillis(), db = db,
                                speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                                result = WakeDiag.RESULT_OTHER_SPEAKER, reason = reason,
                            )
                        )
                        delay(if (mediaActive) WakeGate.MEDIA_NON_WAKE_COOLDOWN_MS else WakeGate.NON_WAKE_COOLDOWN_MS)
                        continue
                    }
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                            result = WakeDiag.RESULT_PENDING, reason = reason,
                        )
                    )
                }

                // 1.0.84 — 미디어(영상·음악) 재생 중에도 온디바이스 템플릿만으로는 절대 깨우지 않는다:
                //          강한 후보(templateOk)일 때만 SpeechRecognizer 로 "헤이 녹스"를 직접 확인하고,
                //          인식기가 인식 자체를 못 한 오류일 때만 엄격 기준(strictFallbackOk)으로 예외 허용한다.
                // 1.0.85 — "초록점이 안 떠도 유튜브가 멈춤": 미디어(유튜브·음악) 재생 중(isMusicActive)에는
                //          SpeechRecognizer 를 절대 열지 않는다. 짧게 열렸다 닫혀도 삼성 One UI 가 유튜브를 일시정지시킨다.
                //          미디어 재생 중에는 사용자가 앱 모양 플로팅 버튼을 직접 눌러 호출하게 한다.
                if (mediaActive) {
                    noiseFloorDb = WakeGate.learnMediaNoiseFloor(noiseFloorDb, db)
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                            result = WakeDiag.RESULT_PENDING,
                            reason = "미디어 재생 중 · SpeechRecognizer 열지 않음(유튜브 정지 방지) · 플로팅 버튼으로 호출",
                        )
                    )
                    delay(WakeGate.MEDIA_NON_WAKE_COOLDOWN_MS)
                    continue
                }

                // ── 1.0.65/1.0.67 — 호출어 경로: 1.2초를 다 녹음하지 않고 0.3초만 지속음을 확인한 뒤
                //    바로 녹음기를 놓아 SpeechRecognizer 가 "헤이 녹스" 첫 마디부터 듣게 한다 ──
                val confirm = ShortArray(shortLen)
                var filled = minOf(n, shortLen)
                System.arraycopy(poll, 0, confirm, 0, filled)
                while (filled < shortLen && currentCoroutineContext().isActive) {
                    val want = minOf(pollLen, shortLen - filled)
                    val got = runCatching { rec.read(confirm, filled, want) }.getOrDefault(0)
                    if (got <= 0) break
                    // 1.0.81 — 확인용 0.3초도 링버퍼에 넣어 "헤이 녹스" 전체 구간으로 템플릿을 다시 본다
                    ring.write(confirm, filled, got)
                    filled += got
                }
                // 1.0.81 — 짧은 후속 200ms 에서 못 넘은 템플릿 기준을 1.8초 링버퍼 전체(직전 0.5초 + 호출어 0.5~1초)로 재평가
                if (profile != null && profile.wakeTemplates.isNotEmpty() && !templateOk) {
                    val fullWindow = ring.snapshotLast(minOf(WakeGate.preTriggerSamples() + postSamples + filled, WakeGate.ringSamples()))
                    val fullSample = VoiceProfileCalc.extract(fullWindow, WakeGate.SAMPLE_RATE)
                    val fullSpeaker = if (fullSample.frames > 0) VoiceProfileCalc.similarity(fullSample, profile) else lastSpeaker
                    val fullTemplate = VoiceProfileCalc.templateSimilarity(fullWindow, profile)
                    if (fullSpeaker != null) lastSpeaker = fullSpeaker
                    if (fullTemplate != null) lastTemplate = fullTemplate
                    if (WakeGate.fastWakeAllowed(fullSpeaker, fullTemplate, hasProfile = true, validFrames = fullSample.frames)) {
                        templateOk = true
                    }
                    if (WakeGate.recognizerFallbackAllowed(true, fullSpeaker, fullTemplate, fullSample.frames)) strictFallbackOk = true
                }
                // 1.0.82 — 짧은 조각 화자 확인을 먼저 하고, SpeechRecognizer·통화로 마이크를 실제로 넘길 때만 녹음기를 놓는다
                //          (타인 목소리로 거절된 경우에는 AudioRecord 를 그대로 유지해 불필요한 마이크 꺼짐·재오픈을 없앤다)
                val allowed = if (profile != null) {
                    val sample = VoiceProfileCalc.extract(confirm.copyOf(filled), WakeGate.SAMPLE_RATE)
                    val similarity = VoiceProfileCalc.similarity(sample, profile)
                    WakeGate.shortSpeakerMatches(similarity, hasProfile = true, validFrames = sample.frames)
                } else true
                if (allowed) releaseRecorder()
                var woke = false
                // 1.0.78 — 화면 꺼짐(!isInteractive): 인식기가 막히거나 실패해도 온디바이스 링버퍼·템플릿 매칭으로 바로 깨운다
                val screenOff = runCatching { getSystemService(PowerManager::class.java)?.isInteractive != true }.getOrDefault(false)
                if (allowed) {
                    // 마이크 충돌을 막기 위해 AudioRecord 를 먼저 놓은 뒤 메인 스레드에서 짧게 1회 인식한다
                    val check = listenForWakeWord(settings.wakeWord)
                    val confirmedByRecognizer = check != null && !check.unavailable
                    if (confirmedByRecognizer) {
                        // 1.0.71 — 기본 깨우기 경로: SpeechRecognizer 가 실제로 호출어 텍스트("헤이 녹스")를 들었을 때만 깨운다
                        if (app.settings.alwaysOnVoice) wakeApp(check!!.query)
                        WakeDiag.record(
                            WakeDiagnostics(
                                atMillis = System.currentTimeMillis(), db = db,
                                result = WakeDiag.RESULT_WOKE_RECOGNIZER, heard = check.heard,
                            )
                        )
                        calibrateOnWakeSuccess(app, db, thresholdDb, ring, profile)
                        misfireStreak = 0
                        woke = true
                    } else if (check?.unavailable == true && strictFallbackOk) {
                        // 1.0.84 — 인식기가 네트워크·오프라인·서버·바쁨 등으로 "인식 자체를 못 한" 오류일 때만,
                        //          엄격 기준(템플릿 0.88+ · 화자 0.65+ · 유효 프레임 7+)을 모두 넘은 경우에만 예외로 깨운다.
                        //          NO_MATCH·다른 문장 인식·타임아웃처럼 인식기가 동작한 경우(check == null)는 절대 깨우지 않는다.
                        if (app.settings.alwaysOnVoice) wakeApp("")
                        WakeDiag.record(
                            WakeDiagnostics(
                                atMillis = System.currentTimeMillis(), db = db,
                                speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                                result = WakeDiag.RESULT_WOKE_TEMPLATE,
                                reason = "호출어 인식기 사용 불가 오류(${check.errorCode ?: ""}) · 엄격한 온디바이스 일치 (템플릿 0.88+ · 화자 0.65+ · 7프레임+)",
                            )
                        )
                        calibrateOnWakeSuccess(app, db, thresholdDb, ring, profile)
                        misfireStreak = 0
                        woke = true
                    } else {
                        // 1.0.84 — 인식기가 실제로 동작했는데 "헤이 녹스"를 못 들었으면(NO_MATCH·다른 문장·타임아웃) 절대 깨우지 않는다.
                        // 1.0.81 — 문턱을 넘어 인식기를 열었는데 NO_MATCH·비호출어(check == null)가 연속 3회 이상이면
                        //          감도 오프셋을 +1.5 올려 주변 잡음 오작동을 줄인다 (인식기 사용 불가 unavailable 는 제외)
                        if (check == null) {
                            misfireStreak++
                            if (app.settings.voiceAutoCalibrate && misfireStreak >= WakeGate.CALIBRATION_MISFIRE_STREAK) {
                                val prev = app.settings.wakeCalibrationOffsetDb
                                val next = WakeGate.autoCalibrateThreshold(prev, WakeGate.WakeCalibration.MISS, misfireStreak, db, thresholdDb)
                                if (next != prev) app.settings.wakeCalibrationOffsetDb = next
                                WakeDiag.record(
                                    WakeDiagnostics(
                                        atMillis = System.currentTimeMillis(), db = db,
                                        speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                                        result = WakeDiag.RESULT_PENDING,
                                        reason = "감도 자동 보정 · 연속 ${misfireStreak}회 오작동으로 문턱 +${WakeGate.CALIBRATION_MISFIRE_STEP}dB (오프셋 ${next}dB)",
                                    )
                                )
                                misfireStreak = 0
                            }
                            if (profile != null && profile.wakeTemplates.isNotEmpty()) {
                                WakeDiag.record(
                                    WakeDiagnostics(
                                        atMillis = System.currentTimeMillis(), db = db,
                                        speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                                        result = WakeDiag.RESULT_RECOGNIZER_FAIL,
                                        reason = "음성인식이 호출어를 알아듣지 못했어요 — 온디바이스 일치만으로는 깨우지 않음 (${misfireStreak}/${WakeGate.CALIBRATION_MISFIRE_STREAK})",
                                    )
                                )
                            }
                        } else if (check?.unavailable == true) {
                            // 1.0.84 — 인식기 오류지만 엄격 기준(템플릿 0.88+ · 화자 0.65+ · 7프레임+) 미달 → 깨우지 않는다
                            misfireStreak++
                            if (profile != null && profile.wakeTemplates.isNotEmpty()) {
                                WakeDiag.record(
                                    WakeDiagnostics(
                                        atMillis = System.currentTimeMillis(), db = db,
                                        speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                                        result = WakeDiag.RESULT_RECOGNIZER_FAIL,
                                        reason = "인식기 사용 불가 오류(${check.errorCode ?: ""}) · 엄격 기준 미달 — 깨우지 않음",
                                    )
                                )
                            }
                        }
                    }
                } else if (profile == null || profile.wakeTemplates.isEmpty()) {
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            result = WakeDiag.RESULT_OTHER_SPEAKER, reason = "짧은 조각 화자 유사도가 기준 미만",
                        )
                    )
                }
                delay(if (woke) WakeGate.COOLDOWN_MS else WakeGate.NON_WAKE_COOLDOWN_MS)
                continue
            }

            // ── 호출어 OFF: 큰 소리 감지 → 링버퍼(직전 0.5초) + 후속 1.0초를 모아 화자(내 목소리)인지 비교 → 내 목소리면 바로 깨운다 ──
            val pre = WakeGate.preTriggerSamples()
            val postLen = WakeGate.postTriggerSamples()
            val chunk = ShortArray(pollLen)
            var post = 0
            while (post < postLen && currentCoroutineContext().isActive) {
                val got = runCatching { rec.read(chunk, 0, minOf(pollLen, postLen - post)) }.getOrDefault(0)
                if (got <= 0) break
                ring.write(chunk, 0, got)
                post += got
            }
            val window = ring.snapshotLast(pre + post)
            val profile = app.voiceProfile.load()
            val sample = VoiceProfileCalc.extract(window, WakeGate.SAMPLE_RATE)
            val similarity = if (profile != null) VoiceProfileCalc.similarity(sample, profile) else null
            val template = VoiceProfileCalc.templateSimilarity(window, profile)
            // 1.0.83 — 호출어 OFF 경로에서도 유성음(피치 있는 발화) 프레임을 세어 단순 쿵·문 닫힘·잡음으로 깨어나지 않게 한다
            val voicedFrames = VoiceProfileCalc.voicedFrameCount(window, WakeGate.SAMPLE_RATE)
            // 1.0.79 — 미디어(영상·음악) 재생 중 보호: 화자 유사도 + 호출어 템플릿(fastWakeAllowed)이 모두 맞을 때만 깨우고,
            //          영상 소리로 SpeechRecognizer 확인 창을 열지 않는다.
            if (mediaActive) {
                // 1.0.82 — 배경 음악 속에서도 유성음(피치 있는 발화)만 세고 완화된 마진으로 화자·호출어 템플릿을 본다
                val mediaPolicy = WakeGate.mediaMatchPolicy(mediaActive = true)
                val mediaFramesOff = WakeGate.mediaVoicedFrames(sample.frames, voicedFrames)
                val fastWake = WakeGate.fastWakeAllowed(
                    similarity, template, hasProfile = profile != null, validFrames = mediaFramesOff,
                    speakerThreshold = mediaPolicy.speakerThreshold,
                    templateThreshold = mediaPolicy.templateThreshold,
                    minFrames = mediaPolicy.minVoicedFrames,
                )
                if (WakeGate.mediaWakeAllowed(
                        mediaActive = true,
                        hasProfile = profile != null,
                        hasWakeTemplate = profile?.wakeTemplates?.isNotEmpty() == true,
                        fastWake = fastWake,
                    )
                ) {
                    releaseRecorder()
                    if (app.settings.alwaysOnVoice) wakeApp("")
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            speakerSimilarity = similarity, templateSimilarity = template,
                            result = WakeDiag.RESULT_WOKE_TEMPLATE, reason = "호출어 꺼짐 · 미디어 재생 중 · 화자·호출어 템플릿 일치",
                        )
                    )
                    delay(WakeGate.COOLDOWN_MS)
                } else {
                    // 1.0.82 — 깨우지 못한 배경 음악 소리도 주변 소음 바닥에 반영한다
                    noiseFloorDb = WakeGate.learnMediaNoiseFloor(noiseFloorDb, db)
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            speakerSimilarity = similarity, templateSimilarity = template,
                            result = WakeDiag.RESULT_OTHER_SPEAKER, reason = "호출어 꺼짐 · 미디어 재생 중 · 화자·템플릿 미일치 · 음성인식기 열지 않음",
                        )
                    )
                    delay(WakeGate.MEDIA_NON_WAKE_COOLDOWN_MS)
                }
                continue
            }
            if (WakeGate.speakerMatches(similarity, hasProfile = profile != null) && profile != null &&
                // 1.0.98 — 호출어 OFF 경로는 화자 유사도 0.62 이상 + 유성음 8프레임 이상일 때만 깨운다 (큰 소리·옆 대화 차단)
                WakeGate.offPathSpeakerAllowed(similarity) &&
                WakeGate.offPathVoicedAllowed(voicedFrames)
            ) {
                // 내 목소리 프로필이 있고 일치하면 바로 깨운다 (호출어 확인을 끈 경우의 기존 동작)
                // 1.0.83 — 유성음(피치 있는 발화) 프레임이 4개 이상일 때만 깨운다 (단순 쿵·잡음 차단)
                releaseRecorder()
                WakeDiag.record(
                    WakeDiagnostics(
                        atMillis = System.currentTimeMillis(), db = db,
                        speakerSimilarity = similarity, templateSimilarity = template,
                        result = WakeDiag.RESULT_WOKE_SPEAKER, reason = "호출어 꺼짐 · 내 목소리 화자 일치",
                    )
                )
                if (app.settings.alwaysOnVoice) wakeApp("")
                delay(WakeGate.COOLDOWN_MS)
            } else if (profile == null) {
                // 1.0.71 — 내 목소리 프로필이 없을 때는 단순 dB 초과만으로 깨우지 않는다: 호출어 텍스트 확인 필수
                releaseRecorder()
                val check = listenForWakeWord(settings.wakeWord)
                if (check != null && !check.unavailable) {
                    if (app.settings.alwaysOnVoice) wakeApp(check.query)
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            result = WakeDiag.RESULT_WOKE_RECOGNIZER, heard = check.heard,
                            reason = "호출어 꺼짐 · 목소리 미등록 · 호출어 확인됨",
                        )
                    )
                    delay(WakeGate.COOLDOWN_MS)
                } else {
                    WakeDiag.record(
                        WakeDiagnostics(
                            atMillis = System.currentTimeMillis(), db = db,
                            speakerSimilarity = similarity, templateSimilarity = template,
                            result = WakeDiag.RESULT_OTHER_SPEAKER,
                            reason = "내 목소리 프로필 미등록 · 호출어 텍스트 확인 실패",
                        )
                    )
                    delay(WakeGate.NON_WAKE_COOLDOWN_MS)
                }
            } else if (!WakeGate.offPathVoicedAllowed(voicedFrames)) {
                // 1.0.83 — 호출어 OFF 경로: 유성음(피치 있는 발화) 프레임이 부족하면 단순 소음으로 보고 깨우지 않는다
                WakeDiag.record(
                    WakeDiagnostics(
                        atMillis = System.currentTimeMillis(), db = db,
                        speakerSimilarity = similarity, templateSimilarity = template,
                        result = WakeDiag.RESULT_OTHER_SPEAKER,
                        reason = "호출어 꺼짐 · 유성음 프레임 부족 (${voicedFrames}/${WakeGate.OFF_PATH_VOICED_MIN_FRAMES}) · 단순 소음 차단",
                    )
                )
                delay(WakeGate.NON_WAKE_COOLDOWN_MS)
            } else {
                WakeDiag.record(
                    WakeDiagnostics(
                        atMillis = System.currentTimeMillis(), db = db,
                        speakerSimilarity = similarity, templateSimilarity = template,
                        result = WakeDiag.RESULT_OTHER_SPEAKER,
                        reason = WakeGate.fastWakeReason(similarity, template, hasProfile = profile != null),
                    )
                )
                delay(WakeGate.NON_WAKE_COOLDOWN_MS)
            }
        }
    }

    /**
     * 1.0.81 — 호출어가 확정됐을 때의 자동 보정:
     *  ① dB 문턱 오프셋: 성공 피드백으로 −1.0(문턱 근처) / −0.5(여유 있을 때) 낮춰 다음엔 더 잘 깨운다.
     *  ② 호출어 음향 템플릿: 1.8초 링버퍼에 유효한 화자/유성음 샘플이 있으면 기존 85% + 새 샘플 15% 가중 평균으로 점진 갱신.
     * 설정 토글 `voiceAutoCalibrate` 가 꺼져 있으면 아무것도 바꾸지 않는다.
     */
    private fun calibrateOnWakeSuccess(app: NexusApp, db: Double, thresholdDb: Int, ring: RingBuffer, profile: VoiceProfile?) {
        if (!app.settings.voiceAutoCalibrate) return
        runCatching {
            val prev = app.settings.wakeCalibrationOffsetDb
            val next = WakeGate.autoCalibrateThreshold(prev, WakeGate.WakeCalibration.CONFIRMED, 0, db, thresholdDb)
            if (next != prev) app.settings.wakeCalibrationOffsetDb = next
        }
        if (profile != null && profile.wakeTemplates.isNotEmpty()) {
            runCatching {
                val window = ring.snapshotLast(minOf(WakeGate.preTriggerSamples() + WakeGate.postTriggerSamples(), WakeGate.ringSamples()))
                val sample = VoiceProfileCalc.extract(window, WakeGate.SAMPLE_RATE)
                if (sample.frames >= WakeGate.FAST_WAKE_MIN_FRAMES) {
                    app.voiceProfile.calibrateWakeTemplate(window, WakeGate.SAMPLE_RATE, 0.15f)
                }
            }
        }
    }

    /** 호출어 확인 결과 (들은 문장 · 호출어 뒤에 이어진 명령 · 인식기 사용 불가 여부 · 오류 코드) */
    private data class WakeWordCheck(val heard: String, val query: String, val unavailable: Boolean = false, val errorCode: Int? = null)

    /**
     * 1.0.56 — 메인 스레드에서 짧은 1회 [SpeechRecognizer] 인식으로 호출어 포함 여부를 확인한다.
     *  - 부분 결과([RecognizerIntent.EXTRA_PARTIAL_RESULTS])에 호출어가 잡히는 즉시 마치고,
     *    호출어 뒤에 말이 이어졌으면 그 문장을 [WakeWordCheck.query] 로 돌려준다.
     *  - 타임아웃·오류·미지원 기기면 무한 대기하지 않고 인식기를 정리(destroy)한 뒤 null 을 돌려준다.
     */
    private suspend fun listenForWakeWord(wakeWord: String): WakeWordCheck? = withContext(Dispatchers.Main) {
        val word = WakeWordMatcher.effectiveWakeWord(wakeWord)
        if (!runCatching { SpeechRecognizer.isRecognitionAvailable(this@AlwaysOnVoiceService) }.getOrDefault(false)) {
            // 1.0.71 — 인식기를 쓸 수 없음(폴백 허용 신호) · 호출어 없이 깨우지는 않는다
            return@withContext WakeWordCheck("", "", unavailable = true)
        }
        suspendCancellableCoroutine<WakeWordCheck?> { cont ->
            val finished = AtomicBoolean(false)
            var unavailable = false
            // 1.0.84 — 인식기 오류 코드 (진단용). ERROR_NETWORK·ERROR_SERVER·ERROR_RECOGNIZER_BUSY 등 인식 자체가 불가한 오류만 unavailable=true 가 된다
            var lastError: Int? = null
            // 1.0.82 — 배경 음악·일시적 인식기 오류로 호출어 확인이 끊기면 140ms 뒤 한 번 더 짧게 듣는다
            var retried = false
            var recognizer: SpeechRecognizer? = null
            lateinit var timeout: Runnable
            fun finish(result: WakeWordCheck?) {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(timeout)
                val current = recognizer
                if (current != null) {
                    runCatching { current.cancel() }
                    runCatching { current.destroy() }
                    recognizer = null
                }
                val out = result ?: if (unavailable) WakeWordCheck("", "", unavailable = true, errorCode = lastError) else null
                if (cont.isActive) cont.resume(out)
            }
            timeout = Runnable { finish(null) }

            fun startOnce() {
                if (finished.get() || !cont.isActive) return
                val r = runCatching { SpeechRecognizer.createSpeechRecognizer(this@AlwaysOnVoiceService) }.getOrNull()
                if (r == null) {
                    finish(WakeWordCheck("", "", unavailable = true))
                    return
                }
                recognizer = r
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        // 1.0.82 — 배경 음악·일시적 인식기 오류(BUSY·CLIENT·AUDIO)면 140ms 뒤 한 번 더 짧게 다시 듣는다
                        if (SpeechTuning.isRetryableError(error) && !retried && !finished.get()) {
                            retried = true
                            mainHandler.removeCallbacks(timeout)
                            runCatching { r.cancel() }
                            runCatching { r.destroy() }
                            recognizer = null
                            mainHandler.postDelayed({ startOnce() }, SPEECH_RETRY_DELAY_MS)
                            return
                        }
                        // 1.0.71 — 무음·못 알아들음이 아닌 오류(네트워크·바인딩 등)만 '인식기 실패'로 표시
                        // 1.0.98 — 인식 자체가 불가한 네트워크·서버 오류만 사용 불가(unavailable)로 본다. BUSY·CLIENT·AUDIO 같은 일시 오류는 깨우지 않는다
                        if (!silence) { lastError = error; unavailable = WakeGate.isRecognizerUnavailableError(error) }
                        finish(null)
                    }
                    override fun onResults(results: Bundle?) {
                        // 1.0.82 — 후보 여러 개(EXTRA_MAX_RESULTS=3) 중 호출어가 든 후보를 살린다 (배경 음악으로 1순위가 흔들릴 때)
                        val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val hit = WakeWordMatcher.firstMatching(candidates, word)
                        finish(
                            if (hit != null) WakeWordCheck(hit, WakeWordMatcher.stripWakeWord(hit, word))
                            else null,
                        )
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (WakeWordMatcher.matches(text, word)) {
                            finish(WakeWordCheck(text, WakeWordMatcher.stripWakeWord(text, word)))
                        }
                    }
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, SpeechTuning.MAX_RESULTS)
                    putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, true)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_100L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
                }
                val started = runCatching { r.startListening(intent) }.isSuccess
                if (!started) {
                    if (!retried && !finished.get()) {
                        retried = true
                        runCatching { r.destroy() }
                        recognizer = null
                        mainHandler.postDelayed({ startOnce() }, SPEECH_RETRY_DELAY_MS)
                        return
                    }
                    unavailable = true
                    finish(null)
                    return
                }
                mainHandler.postDelayed(timeout, WakeGate.WAKE_WORD_LISTEN_TIMEOUT_MS)
            }
            startOnce()
            cont.invokeOnCancellation { mainHandler.post { finish(null) } }
        }
    }

    /**
     * 1.0.82 — 배경 음악·주변 소음·스피커 에코 억제:
     *  - 기기에서 가능한 NoiseSuppressor(노이즈 억제) · AcousticEchoCanceler(에코 제거) · AutomaticGainControl(자동 게인)을
     *    AudioRecord 세션에 붙여 켜고, 녹음기를 놓을 때 함께 해제한다.
     *  - AEC+NS 가 모두 가능한 기기는 통화용 음성처리가 붙는 VOICE_COMMUNICATION 소스를 먼저 열고, 아니면 VOICE_RECOGNITION 을 연다.
     *  - 통화 소스에서 이펙트를 하나도 못 붙이면 녹음기를 닫고 두 번째 소스(VOICE_RECOGNITION)로 다시 시도한다.
     */
    @SuppressLint("MissingPermission") // 1.0.94 — 서비스를 시작하기 전에 RECORD_AUDIO 권한을 확인하고(852 · 2415행) 들어온다
    @Synchronized
    private fun ensureRecorder(): AudioRecord? {
        recorder?.let { r -> if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) return r }
        releaseRecorder()
        val sr = WakeGate.SAMPLE_RATE
        val minBuf = runCatching {
            AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        }.getOrDefault(sr * 2).coerceAtLeast(sr * 2)
        val aecAvailable = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        val nsAvailable = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        val agcAvailable = runCatching { AutomaticGainControl.isAvailable() }.getOrDefault(false)
        for (source in VoiceAudioPolicy.sourceOrder(aecAvailable, nsAvailable)) {
            val src = when (source) {
                // 1.0.85 — VOICE_COMMUNICATION 대신 VOICE_RECOGNITION(폴백 MIC)만 — 통화 상태 오인으로 유튜브가 멈추지 않게
                VoiceAudioPolicy.Source.VOICE_RECOGNITION -> MediaRecorder.AudioSource.VOICE_RECOGNITION
                VoiceAudioPolicy.Source.MIC -> MediaRecorder.AudioSource.MIC
            }
            val r = runCatching {
                AudioRecord(
                    src, sr,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
                )
            }.getOrNull() ?: continue
            if (r.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { r.release() }
                continue
            }
            // 하드웨어 이펙트는 VOICE_RECOGNITION 세션에 붙일 수 있는 것만 켠다 (통화 오디오 소스는 열지 않는다)
            attachVoiceEffects(r.audioSessionId)
            runCatching { r.startRecording() }
            recorder = r
            return r
        }
        return null
    }

    /** 1.0.82 — 기기에서 가능한 하드웨어 이펙트를 세션에 붙이고 실제로 켜진 이름 목록을 돌려준다 */
    @Synchronized
    private fun attachVoiceEffects(sessionId: Int): List<String> {
        val attached = ArrayList<String>(3)
        if (sessionId == 0) return attached
        releaseVoiceEffects()
        if (runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)) {
            runCatching {
                val fx = NoiseSuppressor.create(sessionId)
                if (fx != null) {
                    fx.enabled = true
                    if (fx.enabled) { noiseSuppressor = fx; attached.add(VoiceAudioPolicy.EFFECT_NOISE_SUPPRESSOR) } else fx.release()
                }
            }
        }
        if (runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)) {
            runCatching {
                val fx = AcousticEchoCanceler.create(sessionId)
                if (fx != null) {
                    fx.enabled = true
                    if (fx.enabled) { echoCanceler = fx; attached.add(VoiceAudioPolicy.EFFECT_ECHO_CANCELER) } else fx.release()
                }
            }
        }
        if (runCatching { AutomaticGainControl.isAvailable() }.getOrDefault(false)) {
            runCatching {
                val fx = AutomaticGainControl.create(sessionId)
                if (fx != null) {
                    fx.enabled = true
                    if (fx.enabled) { autoGainControl = fx; attached.add(VoiceAudioPolicy.EFFECT_AUTO_GAIN) } else fx.release()
                }
            }
        }
        return attached
    }

    private fun wakeApp(initialQuery: String = "") {
        mainHandler.post { wakeAppOnMain(initialQuery) }
    }

    /**
     * 1.0.71 — 화면 밖(홈·다른 앱·화면 꺼짐·잠금 화면)에서 호출어로 깨울 때:
     *  - 이제 MainActivity 전체 화면을 절대 띄우지 않는다.
     *  - AlwaysOnVoiceService 안에서 Gemini Live 식 연속 음성통화를 직접 실행하고 작은 플로팅 아이콘 + 아래 자막만 보여 준다.
     *  - 화면이 잠겨 있거나 꺼져 있으면 투명 FloatingVoiceActivity(setShowWhenLocked + setTurnScreenOn)로 잠금화면 위에
     *    플로팅 패널만 띄우고, 화면이 켜져 있으면 TYPE_APPLICATION_OVERLAY 플로팅 아이콘을 띄운다.
     *  - '다른 앱 위에 표시' 권한이 없어 백그라운드에서 액티비티를 못 올리면 고우선순위 전체 화면 인텐트 알림으로 같은 패널을 연다.
     */
    private fun wakeAppOnMain(initialQuery: String = "") {
        val app = application as? NexusApp ?: return
        if (callActive) return
        if (!ContinuousVoiceFlow.shouldKeepService(app.settings.alwaysOnVoice, app.settings.floatingCallButton) && !app.settings.floatingButtonEnabled) return
        if (!micGranted(this)) {
            showWakeNotification(initialQuery)
            return
        }
        val km = getSystemService(KeyguardManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        val locked = (km?.isKeyguardLocked == true) || (pm?.isInteractive == false)
        val canOverlay = runCatching { android.provider.Settings.canDrawOverlays(this) }.getOrDefault(false)
        wakeScreenUpTo()
        if (!locked && canOverlay) {
            ensureOverlay()
        } else {
            // 잠금화면·화면 꺼짐: 잠금화면 위에도 보이는 투명 액티비티로 작은 플로팅 패널만 띄운다 (전체 앱 화면 아님)
            val intent = floatingPanelIntent(initialQuery)
            val launched = runCatching { startActivity(intent) }.isSuccess
            floatingActivityTried = launched
            if (locked && !canOverlay && !NexusApp.isAppInForeground) {
                mainHandler.postDelayed({
                    if (!FloatingVoiceActivity.isOpen()) showWakeNotification(initialQuery)
                }, WAKE_FALLBACK_DELAY_MS)
            }
        }
        startVoiceCallOnMain(initialQuery)
    }

    /** 잠금화면·전체 화면 인텐트 알림용 투명 플로팅 패널 인텐트 */
    private fun floatingPanelIntent(initialQuery: String): Intent =
        Intent(this, FloatingVoiceActivity::class.java).apply {
            action = ACTION_VOICE_CALL
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION
            if (initialQuery.isNotBlank()) putExtra(EXTRA_INITIAL_QUERY, initialQuery)
        }

    // ─────────── 1.0.71 — 서비스 내부 연속 음성통화 ───────────

    /** 서비스 안에서 연속 음성통화 시작 (메인 스레드) */
    private fun startVoiceCallOnMain(initialQuery: String) {
        if (callActive) return
        val app = application as NexusApp
        if (!micGranted(this)) return
        callActive = true
        callPaused = false
        prevVoiceCallActive = app.voiceCallActive
        app.voiceCallActive = true
        // 1.0.88 — 통화 시작 시 클라우드 TTS 호스트 DNS/TCP/TLS 워밍업 (첫 소리 지연 제거)
        runCatching { app.speaker.warmupCloudTts() }
        acquirePartialWakeLock()
        ensureOverlayIfAllowed()
        callJob = scope.launch { runVoiceCall(initialQuery) }
        refreshNotification()
    }

    private fun startExternalCall(query: String) {
        if (callActive) return
        if (!micGranted(this)) return
        ensureOverlayIfAllowed()
        startVoiceCallOnMain(query)
    }

    private fun postTogglePause() {
        mainHandler.post {
            if (!callActive) return@post
            callPaused = !callPaused
            if (callPaused) {
                runCatching { (application as NexusApp).speaker.stop() }
                listenCancel?.invoke()
                FloatingVoiceUi.update(ContinuousVoiceFlow.onPaused(FloatingVoiceUi.state))
            } else {
                FloatingVoiceUi.update(ContinuousVoiceFlow.onResumed(FloatingVoiceUi.state))
            }
        }
    }

    private fun postStopCall(closeFloating: Boolean) {
        mainHandler.post {
            finishCallOnMain(keepResting = !closeFloating && ((application as NexusApp).settings.floatingCallButton || (application as NexusApp).settings.floatingButtonEnabled))
        }
    }

    /** 통화 종료 정리 (메인 스레드) — 플로팅 버튼 모드면 작은 호출 버튼만 남기고 닫는다 */
    private fun finishCallOnMain(keepResting: Boolean) {
        val wasActive = callActive || callJob != null
        callActive = false
        callPaused = false
        listenCancel?.invoke()
        listenCancel = null
        bargeInMonitor?.stop()
        bargeInMonitor = null
        workerJob?.cancel()
        workerJob = null
        taskResults.clear()
        callJob?.cancel()
        callJob = null
        lastCallEndedAt = SystemClock.elapsedRealtime()
        val app = application as NexusApp
        app.voiceWorkerTrack = false
        runCatching { app.speaker.stop() }
        app.voiceCallActive = prevVoiceCallActive
        FloatingVoiceUi.update(ContinuousVoiceFlow.onEnded())
        FloatingVoiceActivity.finishIfOpen()
        if (keepResting && (ContinuousVoiceFlow.shouldShowRestingButton(app.settings.floatingCallButton, false) || app.settings.floatingButtonEnabled)) {
            lastRestingEnsureAt = 0L
            ensureRestingOverlay()
        } else {
            hideOverlay()
        }
        if (!app.settings.alwaysOnVoice) releasePartialWakeLock()
        if (wasActive) refreshNotification()
        // 1.0.72 — 통화가 끝나면 상시 마이크 감시 루프가 반드시 다시 돌아가게 한다
        //          (플로팅 버튼 모드에서만 마이크를 열지 않고, 상시 대기면 즉시 다시 연다)
        if (app.settings.alwaysOnVoice || app.settings.floatingCallButton || app.settings.floatingButtonEnabled) startWakeLoop()
    }

    private sealed class ListenOutcome {
        data class Text(val text: String) : ListenOutcome()
        object Silence : ListenOutcome()
        object Failed : ListenOutcome()
        object Cancelled : ListenOutcome()
    }

    /** 1.0.74 — 통화 AI 답변 한 건: 말할 본문과 이 답변의 맥락 표정 */
    private data class AgentReply(val text: String, val mood: Mood? = null)

    /**
     * 1.0.71 — Gemini Live 식 연속 음성통화 루프.
     *  호출어만 불렀으면 "왜?" → 듣기, 명령이 붙었으면 바로 답 → TTS → 다시 듣기 … 종료어/닫기 버튼까지.
     */
    private suspend fun runVoiceCall(initialQuery: String) {
        val app = application as NexusApp
        var pendingQuery = initialQuery.trim()
        var silentStreak = 0
        try {
            // 감시 루프가 잡고 있던 AudioRecord 를 내려놓고 SpeechRecognizer 에게 마이크를 넘긴다
            // 1.0.80 — AudioRecord 해제 직후 SpeechRecognizer 가 마이크를 안정적으로 잡도록 65ms 여유
            releaseRecorder()
            delay(CALL_START_RELEASE_DELAY_MS)
            if (ContinuousVoiceFlow.invokeAction(pendingQuery) == ContinuousVoiceFlow.InvokeAction.ASK_WHY) {
                // 호출어만 불렀을 때: 먼저 짧게 "왜?" 하고 묻는다
                FloatingVoiceUi.update(ContinuousVoiceFlow.asking())
                speakAndWait(app, ContinuousVoiceFlow.WAKE_REPLY)
            }
            while (currentCoroutineContext().isActive && callActive) {
                if (callPaused) {
                    FloatingVoiceUi.update(ContinuousVoiceFlow.onPaused(FloatingVoiceUi.state))
                    while (callPaused && callActive && currentCoroutineContext().isActive) delay(150L)
                    if (!callActive) break
                    FloatingVoiceUi.update(ContinuousVoiceFlow.onResumed(FloatingVoiceUi.state))
                }
                // 1.0.80 — 2-트랙: 작업처리 AI 가 끝낸 결과가 있으면 조용한 순간에 말하는 AI 가 자연스럽게 보고한다
                val completedTask = taskResults.poll()
                if (completedTask != null) {
                    val notice = VoiceTracks.completionNotice(completedTask)
                    speakTrackNotice(app, notice)
                    if (!callActive) break
                    FloatingVoiceUi.update(ContinuousVoiceFlow.onTtsDone(FloatingVoiceUi.state))
                    continue
                }
                var command = ""
                if (pendingQuery.isNotEmpty()) {
                    // 호출어 뒤에 명령이 바로 붙어 있던 경우: "왜?" 없이 그대로 답한다
                    command = pendingQuery
                    pendingQuery = ""
                } else {
                    // 화자 필터(내 목소리만)가 켜져 있고 프로필이 있으면 듣기 전에 짧게 화자 확인
                    if (!awaitSpeakerGateIfNeeded(app)) {
                        silentStreak++
                        if (ContinuousVoiceFlow.shouldEndAfterSilence(silentStreak)) {
                            speakAndWait(app, ContinuousVoiceFlow.END_REPLY_SILENT)
                            break
                        }
                        continue
                    }
                    if (!callActive) break
                    val outcome = listenForCommand()
                    if (outcome is ListenOutcome.Cancelled) continue
                    if (outcome is ListenOutcome.Silence) {
                        silentStreak++
                        if (ContinuousVoiceFlow.shouldRetryAfterSilence(silentStreak)) {
                            // 한두 번은 조용히 다시 듣는다
                            FloatingVoiceUi.update(ContinuousVoiceFlow.onResumed(FloatingVoiceUi.state))
                            continue
                        }
                        speakAndWait(app, ContinuousVoiceFlow.END_REPLY_SILENT)
                        break
                    }
                    if (outcome is ListenOutcome.Failed) {
                        silentStreak++
                        if (ContinuousVoiceFlow.shouldEndAfterSilence(silentStreak)) {
                            speakAndWait(app, ContinuousVoiceFlow.END_REPLY_SILENT)
                            break
                        }
                        delay(RETRY_DELAY_CALL_FAILED_MS)
                        continue
                    }
                    val text = (outcome as ListenOutcome.Text).text.trim()
                    if (text.isEmpty()) {
                        silentStreak++
                        if (ContinuousVoiceFlow.shouldEndAfterSilence(silentStreak)) break
                        continue
                    }
                    if (ContinuousVoiceFlow.isStopCommand(text)) {
                        FloatingVoiceUi.update(ContinuousVoiceFlow.onFinalUser(FloatingVoiceUi.state, text))
                        speakAndWait(app, ContinuousVoiceFlow.END_REPLY_STOP)
                        break
                    }
                    silentStreak = 0
                    command = text
                }
                if (!callActive) break
                if (ContinuousVoiceFlow.isStopCommand(command)) {
                    FloatingVoiceUi.update(ContinuousVoiceFlow.onFinalUser(FloatingVoiceUi.state, command))
                    speakAndWait(app, ContinuousVoiceFlow.END_REPLY_STOP)
                    break
                }
                // 1.0.80 — 2-트랙 분리: 시간이 걸리는 작업(검색·리서치·코딩·복잡한 화면 조작·원격 명령)은
                //          작업처리 AI(백그라운드 워커)로 넘기고, 말하는 AI 는 "응, 뒤에서 처리해 둘게." 하고 통화를 이어 간다
                if (VoiceTracks.needsBackgroundWorker(command) && !VoiceTracks.isInstantInlineOnly(command) && workerJob?.isActive != true) {
                    FloatingVoiceUi.update(ContinuousVoiceFlow.onFinalUser(FloatingVoiceUi.state, command))
                    startBackgroundWorker(app, command)
                    // 1.0.85 — "작업 과정은 말로 하지마": 위임 안내(WORKER_ACK)를 말하지 않고 조용히 실행한다 (완료 시에만 보고)
                    if (!callActive) break
                    FloatingVoiceUi.update(ContinuousVoiceFlow.onTtsDone(FloatingVoiceUi.state))
                    continue
                }
                // 내 말 확정 → AI 에 전달 → 답변 + TTS
                FloatingVoiceUi.update(ContinuousVoiceFlow.onFinalUser(FloatingVoiceUi.state, command))
                // 1.0.80 — 작업처리 AI 가 아직 돌고 있으면 말하는 AI 트랙은 AgentState 를 건드리지 않고 독립적으로 즉답한다
                val reply: AgentReply = if (workerJob?.isActive == true) {
                    quickVoiceTrackReply(app, command)
                } else {
                    askAgentAndWait(app, command)
                }
                if (!callActive) break
                // 1.0.80 — 음성-대본 실시간 동기화 + 말 중간 끊기(Barge-in)
                val interrupted = awaitSpeechSynced(app, reply)
                if (!callActive) break
                if (interrupted) {
                    // 말을 자르고 바로 사용자 말을 받는다 (onBargeIn 으로 LISTENING 전환됨)
                    continue
                }
                // 1.0.74 — 답변 맥락 표정(예: 집중·계산 → 찌푸림, 놀람, 사과, 궁금…)을 플로팅 아이콘에도 같이 넘긴다
                FloatingVoiceUi.update(ContinuousVoiceFlow.onAnswer(FloatingVoiceUi.state, reply.text.ifBlank { "…" }, reply.mood))
                awaitSpeechDone(app)
                if (!callActive) break
                // TTS 가 끝나면 자동으로 다시 듣는다 (연속 대화)
                FloatingVoiceUi.update(ContinuousVoiceFlow.onTtsDone(FloatingVoiceUi.state))
            }
        } catch (t: Throwable) {
            if (t !is kotlinx.coroutines.CancellationException) {
                runCatching { CrashLog.write(filesDir, CrashLog.format("voiceCall", t)) }
            }
        } finally {
            mainHandler.post { if (callActive) finishCallOnMain(keepResting = true) }
        }
    }

    /** 화자 필터(내 목소리만) — 켜져 있고 프로필이 있으면 듣기 전에 짧게 확인한다 */
    private suspend fun awaitSpeakerGateIfNeeded(app: NexusApp): Boolean {
        // 1.0.74 — 이미 호출어·통화 버튼으로 시작된 연속 통화 중에는 매 턴 화자 게이트(AudioRecord)를 다시 열지 않는다.
        //          마이크를 두 번 열고 닫지 않고 곧바로 SpeechRecognizer(listenForCommand)를 켠다.
        if (callActive) return true
        val profile = app.voiceProfile.load()
        if (!VoiceSpeakerGate.shouldGateBeforeListen(app.settings.voiceOnlyFilterEnabled, profile != null, callActive)) return true
        FloatingVoiceUi.update(FloatingVoiceUi.state.copy(phase = CaptionPhase.LISTENING, userText = ""))
        val gate = SpeakerGate(this, app.voiceProfile, { app.settings.voiceOnlyFilterEnabled })
        val result = runCatching { gate.awaitMyVoice(6_000L) }.getOrDefault(VoiceSpeakerGate.Result.PASS)
        return result == VoiceSpeakerGate.Result.PASS
    }

    /** TTS 를 말하고 끝날 때까지 기다린다 ("왜?" 같은 짧은 안내용) */
    private suspend fun speakAndWait(app: NexusApp, text: String, timeoutMs: Long = 12_000L) {
        // 1.0.74 — "왜?" 같은 짧은 고정 안내음은 로컬 파일 캐시로 네트워크 없이 0ms 재생.
        // 1.0.90 — 재생이 실제로 끝난 뒤(OnCompletionListener)에만 onDone 이 오고, 여기에 짧은 여유(140ms)를 더 둔 뒤
        //          다음 단계(listenForCommand 의 SpeechRecognizer)로 넘어가 "왜?" 소리가 마이크/오디오 포커스에 씹히지 않는다.
        val cachePrefix = ShortPhraseCache.prefixFor(text)
        if (cachePrefix != null) {
            val cached = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    val done = AtomicBoolean(false)
                    lateinit var timeout: Runnable
                    fun finish(v: Boolean) {
                        if (!done.compareAndSet(false, true)) return
                        mainHandler.removeCallbacks(timeout)
                        if (cont.isActive) cont.resume(v)
                    }
                    timeout = Runnable { finish(true) }
                    mainHandler.postDelayed(timeout, timeoutMs)
                    val started = runCatching { app.speaker.sayShortCached(text, cachePrefix) { finish(true) } }.getOrDefault(false)
                    if (!started) finish(false)
                    cont.invokeOnCancellation { mainHandler.post { runCatching { app.speaker.stop() }; finish(true) } }
                }
            }
            if (cached) {
                delay(CACHED_SPEAK_SETTLE_MS)
                return
            }
        }
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine<Unit> { cont ->
                val done = AtomicBoolean(false)
                lateinit var timeout: Runnable
                fun finish() {
                    if (!done.compareAndSet(false, true)) return
                    mainHandler.removeCallbacks(timeout)
                    if (cont.isActive) cont.resume(Unit)
                }
                timeout = Runnable { finish() }
                mainHandler.postDelayed(timeout, timeoutMs)
                runCatching { app.speaker.say(text, flush = true, onDone = { finish() }) }
                cont.invokeOnCancellation { mainHandler.post { finish() } }
            }
        }
        // 1.0.90 — 오프라인/기기 TTS 로 읽은 경우에도 소리가 끝난 뒤 여유를 두고 마이크를 연다
        delay(CACHED_SPEAK_SETTLE_MS)
    }

    /**
     * 1.0.71 — 사용자 말 한 마디를 듣는다. 부분 결과는 플로팅 자막("나: ...")에 실시간으로, 확정은 결과로 돌려준다.
     * 침묵(ERROR_NO_MATCH / SPEECH_TIMEOUT / 제한 시간)은 [ListenOutcome.Silence] 로 구분한다.
     */
    private suspend fun listenForCommand(): ListenOutcome = withContext(Dispatchers.Main) {
        if (!runCatching { SpeechRecognizer.isRecognitionAvailable(this@AlwaysOnVoiceService) }.getOrDefault(false)) {
            return@withContext ListenOutcome.Failed
        }
        suspendCancellableCoroutine<ListenOutcome> { cont ->
            val finished = AtomicBoolean(false)
            var lastPartial = ""
            var retried = false
            var recognizer: SpeechRecognizer? = null
            lateinit var timeout: Runnable
            fun finish(result: ListenOutcome) {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(timeout)
                listenCancel = null
                runCatching { recognizer?.cancel() }
                runCatching { recognizer?.destroy() }
                recognizer = null
                if (cont.isActive) cont.resume(result)
            }
            listenCancel = { finish(ListenOutcome.Cancelled) }
            timeout = Runnable { finish(ListenOutcome.Silence) }

            fun startOnce() {
                if (finished.get() || !cont.isActive) return
                val r = runCatching { SpeechRecognizer.createSpeechRecognizer(this@AlwaysOnVoiceService) }.getOrNull()
                if (r == null) {
                    finish(ListenOutcome.Failed)
                    return
                }
                recognizer = r
                FloatingVoiceUi.update(FloatingVoiceUi.state.copy(phase = CaptionPhase.LISTENING, userText = ""))
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                    override fun onError(error: Int) {
                        val silence = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        // 1.0.80 — ERROR_RECOGNIZER_BUSY · ERROR_CLIENT · ERROR_AUDIO 는 즉시 포기하지 않고
                        //          기존 인식기를 destroy() 한 뒤 140ms 후 1회 자동 재시도한다
                        val retryable = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_AUDIO
                        if (retryable && !retried && !finished.get()) {
                            retried = true
                            mainHandler.removeCallbacks(timeout)
                            runCatching { r.cancel() }
                            runCatching { r.destroy() }
                            recognizer = null
                            mainHandler.postDelayed({ startOnce() }, SPEECH_RETRY_DELAY_MS)
                            return
                        }
                        finish(if (silence) ListenOutcome.Silence else ListenOutcome.Failed)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        if (text.isBlank()) return
                        lastPartial = text
                        FloatingVoiceUi.update(ContinuousVoiceFlow.onPartial(FloatingVoiceUi.state, text))
                    }
                    override fun onResults(results: Bundle?) {
                        // 1.0.82 — 후보 3개 중 첫 번째 비어 있지 않은 결과를 쓰고, 전부 비어 있으면 마지막 부분 결과로 살린다
                        val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val text = candidates.firstOrNull { it.isNotBlank() }.orEmpty().ifBlank { lastPartial }
                        finish(if (text.isBlank()) ListenOutcome.Silence else ListenOutcome.Text(text.trim()))
                    }
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    // 1.0.82 — 배경 음악·소음 속 음성인식: 후보 3개 · 형식 보정을 켜 문장을 끝까지 잡는다
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, SpeechTuning.MAX_RESULTS)
                    putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, SpeechTuning.ENABLE_FORMATTING)
                    // 1.0.80 — 말 중간에 숨 쉴 때 문장이 뚝 끊기지 않도록 침묵 대기를 1.25초 · 중간 0.9초 · 최소 발화 1.2초로 늘린다
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, COMMAND_COMPLETE_SILENCE_MS)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, COMMAND_POSSIBLY_COMPLETE_SILENCE_MS)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
                }
                val started = runCatching { r.startListening(intent) }.isSuccess
                if (!started) {
                    if (!retried) {
                        retried = true
                        runCatching { r.destroy() }
                        recognizer = null
                        mainHandler.postDelayed({ startOnce() }, SPEECH_RETRY_DELAY_MS)
                    } else {
                        finish(ListenOutcome.Failed)
                    }
                    return
                }
                mainHandler.postDelayed(timeout, ContinuousVoiceFlow.LISTEN_WINDOW_MS)
            }
            startOnce()
            cont.invokeOnCancellation { mainHandler.post { finish(ListenOutcome.Cancelled) } }
        }
    }

    /**
     * AI 에게 음성 명령을 보내고 답변 말풍선 텍스트가 나올 때까지 기다린다 (TTS 는 AgentEngine 이 app.voiceCallActive 로 직접 말한다).
     * 1.0.73 — 대기 중 ① streamText 가 들어오는 즉시 플로팅 자막에 실시간 반영, ② 1초 넘게 답이 안 오면
     *          사람처럼 짧은 추임새(필러)를 먼저 말한다.
     */
    private suspend fun askAgentAndWait(app: NexusApp, command: String, timeoutMs: Long = 120_000L, silent: Boolean = false): AgentReply {
        val startedAt = SystemClock.elapsedRealtime()
        val moodAtStart = app.agent.state.value.responseMoodAt
        while (app.agent.state.value.running && callActive && SystemClock.elapsedRealtime() - startedAt < 20_000L) delay(120L)
        if (!callActive) return AgentReply("")
        val beforeCount = app.agent.chat.value.size
        withContext(Dispatchers.Main) { runCatching { app.agent.submitVoice(command, null) } }
        var sawRunning = false
        var lastStream = ""
        var fillerSpoken = false
        while (currentCoroutineContext().isActive && callActive) {
            val st = app.agent.state.value
            val running = st.running
            if (running) sawRunning = true
            // 1.0.73 — 실시간 스트리밍 자막
            // 1.0.80 — 소리 나오기 전에는 대본을 먼저 띄우지 않는다: 음성이 꺼져 있을 때만 즉시, 켜져 있으면 실제 소리와 동기화
            val stream = st.streamText
            if (stream.isNotBlank() && stream != lastStream) {
                lastStream = stream
                if (!silent && app.settings.voiceFeedback == "off") {
                    FloatingVoiceUi.update(ContinuousVoiceFlow.onStreaming(FloatingVoiceUi.state, stream))
                }
            }
            // 1.0.80 — 스트리밍 중에도 TTS 소리가 실제로 나온 만큼(spokenChars/totalSpeechChars) 한 글자씩 타자 치듯 채운다
            if (!silent && app.settings.voiceFeedback != "off" && stream.isNotBlank() &&
                (app.speaker.speaking.value || app.speaker.speechStartedAt.value > 0L)
            ) {
                val synced = ContinuousVoiceFlow.onSpeakingProgress(
                    FloatingVoiceUi.state, stream,
                    app.speaker.spokenChars.value, app.speaker.speechTotalChars.value,
                    voiceSync = true, mood = st.stageMood ?: st.responseMood,
                )
                if (synced.noxText != FloatingVoiceUi.state.noxText || synced.phase != FloatingVoiceUi.state.phase) {
                    FloatingVoiceUi.update(synced)
                }
            }
            // 1.0.85 — "작업 과정은 말로 하지마": 중간 추임새(필러)·진행 멘트를 TTS 로 읽지 않는다.
            //          조용히 실행하고 최종 완료(또는 실패) 시점에만 짧게 보고한다.
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (!silent && ContinuousVoiceFlow.shouldSpeakFiller(
                    command = command,
                    elapsedMs = elapsed,
                    answered = stream.isNotBlank(),
                    speaking = app.speaker.speaking.value,
                    alreadySpoke = fillerSpoken,
                )
            ) {
                // 1.0.85 — 중간 발화 금지: fillerSpoken 플래그만 세우고 소리·자막으로 중계하지 않는다
                fillerSpoken = true
            }
            if (sawRunning && !running) break
            if (!sawRunning && SystemClock.elapsedRealtime() - startedAt > 8_000L) break
            if (SystemClock.elapsedRealtime() - startedAt > timeoutMs) break
            delay(AGENT_POLL_MS)
        }
        if (!sawRunning) return AgentReply("")
        val items = app.agent.chat.value
        val fresh = items.drop(beforeCount.coerceAtMost(items.size))
        val answer = fresh.lastOrNull { it.role == Role.NEXUS && it.text.isNotBlank() }?.text
            ?: items.lastOrNull { it.role == Role.NEXUS && it.text.isNotBlank() }?.text.orEmpty()
        // 1.0.74 — 이번 턴에 정해진 맥락 표정(태그 또는 문맥 추론)을 함께 돌려준다
        val st = app.agent.state.value
        val replyMood = if (st.responseMoodAt > moodAtStart) st.responseMood else null
        return AgentReply(InlineCommandParser.stripTags(answer), replyMood)
    }

    /**
     * 1.0.80 — 음성-대본 실시간 동기화 + 말 중간 끊기(Barge-in).
     *  - TTS 소리가 실제로 스피커에서 나오기 시작한 시점부터 spokenChars/totalSpeechChars 진행률에 맞춰
     *    대본을 한 글자씩 타자 치듯 채운다 (소리 전에는 절대 대본을 먼저 띄우지 않는다).
     *  - 말하는 동안에도 마이크(BargeInMonitor)를 계속 열어 두어 사용자가 말을 걸면 즉시 발화를 끊고
     *    대본 타이핑도 멈춘 뒤 LISTENING 으로 돌아간다.
     *  - 반환값 true = Barge-in 으로 발화를 끊었다.
     */
    private suspend fun awaitSpeechSynced(app: NexusApp, reply: AgentReply): Boolean {
        val full = InlineCommandParser.stripTags(reply.text).ifBlank { "…" }
        val voiceSync = app.settings.voiceFeedback != "off"
        if (!voiceSync) {
            FloatingVoiceUi.update(ContinuousVoiceFlow.onAnswer(FloatingVoiceUi.state, full, reply.mood))
            return false
        }
        val startedAt = SystemClock.elapsedRealtime()
        bargeInterrupted = false
        var sawSpeaking = app.speaker.speaking.value
        var quietSince = 0L
        // 말하는 동안 마이크를 계속 열어 둔다 (Barge-in 감지)
        val monitor = BargeInMonitor(this, app.voiceProfile)
        bargeInMonitor = monitor
        monitor.start(scope) {
            // 사용자 발화 감지 → 즉시 AI 발화 정지 (대본 타이핑도 멈춤)
            bargeInterrupted = true
            runCatching { app.speaker.stop() }
        }
        try {
            while (currentCoroutineContext().isActive && callActive) {
                if (bargeInterrupted) break
                val speaking = app.speaker.speaking.value
                val speechAt = app.speaker.speechStartedAt.value
                val spoken = app.speaker.spokenChars.value
                val total = app.speaker.speechTotalChars.value
                if (!sawSpeaking && (speaking || speechAt > 0L || spoken > 0)) sawSpeaking = true
                if (sawSpeaking && !speaking) break
                val now = SystemClock.elapsedRealtime()
                if (!sawSpeaking) {
                    if (quietSince == 0L) quietSince = now
                    if (now - quietSince > NO_SPEECH_START_TIMEOUT_MS) break
                }
                if (now - startedAt > 120_000L) break
                // 실제 소리가 시작된 뒤부터 말한 만큼만 자막에 보여 준다 (소리 전에는 비워 둔다)
                if (sawSpeaking && speechAt > 0L) {
                    val synced = ContinuousVoiceFlow.onSpeakingProgress(
                        FloatingVoiceUi.state, full, spoken, total, voiceSync = true, mood = reply.mood,
                    )
                    if (synced.noxText != FloatingVoiceUi.state.noxText) FloatingVoiceUi.update(synced)
                }
                delay(SPEECH_SYNC_POLL_MS)
            }
        } finally {
            monitor.stop()
            bargeInMonitor = null
        }
        if (bargeInterrupted) {
            // 말을 자르고 바로 사용자 말을 받는다. 마이크가 SpeechRecognizer 에 완전히 넘어갈 짧은 여유
            FloatingVoiceUi.update(ContinuousVoiceFlow.onBargeIn(FloatingVoiceUi.state))
            delay(BARGE_IN_RELEASE_DELAY_MS)
            return true
        }
        // 발화가 끝났으면 대본 전체를 확정 표시
        val totalNow = maxOf(1, app.speaker.speechTotalChars.value)
        FloatingVoiceUi.update(
            ContinuousVoiceFlow.onSpeakingProgress(FloatingVoiceUi.state, full, totalNow, totalNow, voiceSync = true, mood = reply.mood)
        )
        awaitSpeechDone(app)
        return false
    }

    /** 1.0.80 — 짧은 안내(작업처리 위임 확인·완료 보고)를 음성과 대본 동기화로 말한다 */
    private suspend fun speakTrackNotice(app: NexusApp, text: String): Boolean {
        if (app.settings.voiceFeedback == "off") {
            FloatingVoiceUi.update(ContinuousVoiceFlow.onAnswer(FloatingVoiceUi.state, text, null))
            return false
        }
        runCatching {
            app.speaker.say(VoiceTuning.trimForSpeech(VoiceTuning.stripForSpeech(text), VoiceTuning.VOICE_CALL_MAX_CHARS), flush = true)
        }
        return awaitSpeechSynced(app, AgentReply(text, null))
    }

    /**
     * 1.0.80 — 2-트랙: 시간이 걸리는 작업을 작업처리 AI(백그라운드 워커)에게 넘긴다.
     *  - 별도 코루틴에서 AgentEngine 작업을 독립 실행하고(스피커를 건드리지 않는다), 끝나면 결과 큐에 넣는다.
     *  - 말하는 AI 는 통화를 바로 이어 가고, 다음 턴/조용한 순간에 "아까 시킨 거 완료됐어." 로 보고한다.
     */
    private fun startBackgroundWorker(app: NexusApp, command: String) {
        workerJob?.cancel()
        app.voiceWorkerTrack = true
        workerJob = scope.launch {
            try {
                val reply = askAgentAndWait(app, command, timeoutMs = 300_000L, silent = true)
                if (callActive) {
                    taskResults.enqueue(command, reply.text.ifBlank { if (reply.text.isBlank()) "처리했어." else reply.text }, ok = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                runCatching { CrashLog.write(filesDir, CrashLog.format("voiceWorker", t)) }
                if (callActive) taskResults.enqueue(command, "작업 중 오류가 났어: ${t.message?.take(80)}", ok = false)
            } finally {
                app.voiceWorkerTrack = false
            }
        }
    }

    /** 1.0.80 — 작업처리 AI 가 돌고 있을 때 말하는 AI 트랙(대화 전담): AgentState 를 건드리지 않고 즉답한다 */
    private suspend fun quickVoiceTrackReply(app: NexusApp, command: String): AgentReply {
        var streamStarted = false
        val text = app.agent.quickVoiceChat(command) { full ->
            if (app.settings.voiceFeedback != "off") {
                if (!streamStarted) streamStarted = runCatching { app.speaker.voiceStreamBegin { } }.getOrDefault(false)
                if (streamStarted) runCatching { app.speaker.voiceStreamUpdate(full) }
            }
        }
        if (streamStarted) runCatching { app.speaker.voiceStreamUpdate(text, final = true) }
        if (app.settings.voiceFeedback != "off" && !streamStarted && text.isNotBlank()) {
            runCatching {
                app.speaker.say(VoiceTuning.trimForSpeech(VoiceTuning.stripForSpeech(text), VoiceTuning.VOICE_CALL_MAX_CHARS), flush = true)
            }
        }
        val mood = if (text.isBlank()) null else SpeakingMood.infer(text)
        return AgentReply(text, mood)
    }

    /** 에이전트 답변 TTS 가 끝날 때까지 기다린다 */
    private suspend fun awaitSpeechDone(app: NexusApp, timeoutMs: Long = 120_000L) {
        val startedAt = SystemClock.elapsedRealtime()
        var sawSpeaking = app.speaker.speaking.value
        var quietSince = 0L
        while (currentCoroutineContext().isActive && callActive) {
            val speaking = app.speaker.speaking.value
            if (speaking) {
                sawSpeaking = true
                quietSince = 0L
            }
            if (sawSpeaking && !speaking) break
            if (!sawSpeaking) {
                if (quietSince == 0L) quietSince = SystemClock.elapsedRealtime()
                // 1.0.80 — 방금 발화가 끝난 상태면 2.5초를 기다리지 않고 바로 다음 단계로 넘어간다
                val endedAt = app.speaker.speechEndedAt.value
                if (endedAt > 0L && System.currentTimeMillis() - endedAt < 1_500L) break
                if (SystemClock.elapsedRealtime() - quietSince > 2_500L) break
            }
            if (SystemClock.elapsedRealtime() - startedAt > timeoutMs) break
            delay(80L)
        }
        // 1.0.73 — TTS 가 끝난 뒤 다음 듣기로 돌아가는 고정 여유를 0.26초 → 0.12초로 줄인다
        delay(CALL_LISTEN_RESUME_DELAY_MS)
    }

    // ─────────── 1.0.71 — 플로팅 오버레이 ───────────

    private fun overlayAllowed(): Boolean =
        runCatching { android.provider.Settings.canDrawOverlays(this) }.getOrDefault(false)

    private fun ensureOverlayIfAllowed() {
        if (overlayAllowed()) runCatching { ensureOverlay() }
    }

    private fun ensureOverlay() {
        if (!overlayAllowed()) return
        val o = overlay ?: FloatingVoiceOverlay(this).also { overlay = it }
        runCatching { o.show() }
        o.render(FloatingVoiceUi.state)
    }

    /** 대기 중 플로팅 UI — 1.0.84: 평소(IDLE)에는 설정이 켜져 있으면 화면 가장자리에 앱 모양 플로팅 버튼을 띄운다. 통화 중일 때만 상단 중앙 배지·대본 */
    private fun ensureRestingOverlay() {
        val app = application as NexusApp
        // 1.0.76 — 시리식: 호출어로 통화가 시작(callActive && inCall)된 동안에만 상단 중앙 배지를 띄운다
        if (callActive && FloatingVoiceUi.state.inCall && SiriBadgeSpec.shouldShow(FloatingVoiceUi.state)) {
            ensureOverlay()
            return
        }
        if (FloatingVoiceUi.state.phase != CaptionPhase.IDLE) FloatingVoiceUi.update(ContinuousVoiceFlow.onEnded())
        // 1.0.84 — 평소(IDLE): 앱 모양 플로팅 버튼이 켜져 있으면 가장자리에 버튼을 유지한다. 끄면 모두 숨김
        if (app.settings.floatingButtonEnabled) ensureOverlay() else hideOverlay()
        lastRestingEnsureAt = SystemClock.elapsedRealtime()
    }

    private fun hideOverlay() {
        runCatching { overlay?.hide() }
    }

    private fun ensureWakeChannel() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(WAKE_CHANNEL_ID) != null) return
            val ch = NotificationChannel(WAKE_CHANNEL_ID, "호출어 깨우기", NotificationManager.IMPORTANCE_HIGH)
            ch.description = "화면 밖·잠금 화면에서 호출어를 부르면 바로 열 수 있는 전체 화면 알림"
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    /** 1.0.56 — USE_FULL_SCREEN_INTENT 고우선순위 알림 (잠금 화면·꺼진 화면에서도 배너로 바로 열기) */
    private fun showWakeNotification(initialQuery: String) {
        ensureWakeChannel()
        // 1.0.71 — 전체 앱 화면이 아니라 잠금화면 위 투명 플로팅 패널을 여는 전체 화면 인텐트
        val open = floatingPanelIntent(initialQuery)
        val pi = PendingIntent.getActivity(
            this, 2, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val word = runCatching { (application as NexusApp).settings.wakeWord }.getOrDefault(WakeWordMatcher.DEFAULT_WAKE_WORD)
        val text = if (initialQuery.isNotBlank()) initialQuery else "호출어 '$word' 를 들었어요 · 눌러서 바로 말하기"
        val n = NotificationCompat.Builder(this, WAKE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("NOX 음성통화")
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { getSystemService(NotificationManager::class.java)?.notify(WAKE_NOTIF_ID, n) }
    }

    private fun ensureChannel() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(CHANNEL_ID, "상시 마이크 대기", NotificationManager.IMPORTANCE_LOW)
            ch.description = "조용할 땐 절전 대기하고, 큰 소리가 나면 내 목소리인지 확인해 바로 듣습니다."
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, AlwaysOnVoiceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val s = runCatching { (application as NexusApp).settings }.getOrNull()
        val threshold = s?.wakeDbThreshold ?: Settings.WAKE_DB_DEFAULT
        val floatingOnly = s != null && !s.alwaysOnVoice && (s.floatingCallButton || s.floatingButtonEnabled)
        val text = if (floatingOnly) {
            "플로팅 버튼 대기 중 · 가장자리의 NOX 앱 모양 아이콘을 한 번 누르면 바로 연속 음성통화 (마이크 꺼짐)"
        } else {
            WakeGate.notificationText(
                thresholdDb = threshold,
                wakeWordEnabled = s?.wakeWordEnabled ?: true,
                wakeWord = s?.wakeWord ?: WakeWordMatcher.DEFAULT_WAKE_WORD,
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (floatingOnly) "NOX 플로팅 버튼 대기 중" else "NOX 상시 대기 중")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .addAction(0, "끄기", stop)
            .build()
    }

    /** 1.0.56 — 설정에서 호출어·감도를 바꾸면 실행 중인 알림 문구를 바로 갱신한다 */
    private fun refreshNotification() {
        mainHandler.post {
            if (loopJob?.isActive != true) return@post
            runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification()) }
        }
    }

    companion object {
        const val ACTION_WAKE = "com.nexus.agent.action.VOICE_WAKE"
        const val EXTRA_INITIAL_QUERY = "com.nexus.agent.extra.INITIAL_QUERY"
        const val ACTION_STOP = "com.nexus.agent.action.ALWAYS_ON_STOP"
        /** 1.0.71 — 투명 잠금화면 플로팅 패널 액티비티용 액션 */
        const val ACTION_VOICE_CALL = "com.nexus.agent.action.VOICE_CALL"
        const val CHANNEL_ID = "nox_always_on"
        const val NOTIF_ID = 41041
        /** 1.0.56 — 화면 밖 호출 깨우기 알림 채널·ID·폴백 지연·화면 밝힘 시간 */
        const val WAKE_CHANNEL_ID = "nox_wake_call"
        const val WAKE_NOTIF_ID = 41056
        const val WAKE_FALLBACK_DELAY_MS = 1_500L
        const val SCREEN_WAKE_MS = 5_000L
        /** 1.0.72 — 감시 루프가 예외·종료로 끊겼을 때 다시 이어 붙이기 전 짧은 숨 고르기 */
        const val WAKE_LOOP_RESTART_DELAY_MS = 600L
        /**
         * 1.0.80 — 음성인식 인식률 개선: 말 중간에 숨 쉴 때 문장이 뚝 끊기지 않도록
         * 말끝 침묵 종료 대기 0.65초 → 1.25초 · 중간 쉬는 침묵 0.5초 → 0.9초 · 최소 발화 길이 1.2초.
         */
        const val COMMAND_COMPLETE_SILENCE_MS = 1250L
        const val COMMAND_POSSIBLY_COMPLETE_SILENCE_MS = 900L
        const val EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS = 1200L
        /** 1.0.80 — 음성인식기 ERROR_RECOGNIZER_BUSY · ERROR_CLIENT · ERROR_AUDIO 시 destroy() 뒤 자동 재시도 지연 */
        const val SPEECH_RETRY_DELAY_MS = 140L
        /** 1.0.80 — 통화 시작 시 녹음기를 놓고 SpeechRecognizer 에게 마이크를 넘기는 최소 안전 여유 (0.035초 → 0.065초) */
        const val CALL_START_RELEASE_DELAY_MS = 65L
        /** 1.0.90 — "왜?" 등 짧은 안내음 재생이 끝난 뒤 마이크(SpeechRecognizer)를 열기 전 여유 (소리 잘림 방지) */
        const val CACHED_SPEAK_SETTLE_MS = 140L
        /** 1.0.80 — Barge-in 으로 발화를 자른 뒤 SpeechRecognizer 에게 마이크를 넘기기 전 여유 */
        /** 1.0.81 — 말 중간 끊기 후 바로 듣기 진입: 마이크 해제 지연 140 → 60ms (재시도 없이 즉시 듣기) */
        const val BARGE_IN_RELEASE_DELAY_MS = 60L
        /** 1.0.80 — 음성-대본 동기화 폴링 간격(ms) */
        const val SPEECH_SYNC_POLL_MS = 40L
        /** 1.0.80 — TTS 소리가 이 시간 안에 시작되지 않으면 대본 전체를 보여 주고 넘어간다 */
        const val NO_SPEECH_START_TIMEOUT_MS = 6_000L
        /** 1.0.74 — 필러·본 답변 TTS 후 다시 듣기로 돌아가는 전환 여유 (0.12초 → 0.04초) */
        const val CALL_LISTEN_RESUME_DELAY_MS = 40L
        /** 1.0.74 — 통화 중 인식기 오류 뒤 재시도 대기 (0.45초 → 0.12초) */
        const val RETRY_DELAY_CALL_FAILED_MS = 120L
        /** 1.0.73 — askAgentAndWait 폴링 간격 (100ms → 60ms · 자막·필러 반응을 빠르게) */
        const val AGENT_POLL_MS = 60L
        // 1.0.79 — 대기 중 SpeechRecognizer 연속 리스닝(1.0.78 RECOGNIZER_RESTART_DELAY_MS · RECOGNIZER_RETRY_MS) 완전 제거:
        //          영상·음악 재생이 멈추지 않도록 대기 중에는 SpeechRecognizer 를 절대 열지 않는다.

        /** 1.0.85 — 채팅 입력창 타이핑 일시정지 상태 (앱 프로세스 공용) */
        @Volatile private var chatTypingPaused: Boolean = false
        @Volatile private var chatTypingAt: Long = 0L

        /**
         * 1.0.85 — 채팅 입력창에 타이핑 중이거나 포커스·초안이 있을 때 상시 마이크 감시를 잠시 멈춘다.
         * 타자 소리·주변 소음으로 마이크를 켜지 않도록 녹음기를 바로 놓고, 끝나면 3초 뒤 자동 복구된다.
         */
        fun setChatTypingPaused(paused: Boolean) {
            chatTypingPaused = paused
            chatTypingAt = SystemClock.elapsedRealtime()
            if (paused) runningInstance?.releaseRecorderNow()
            // 앱 포그라운드에서는 플로팅 버튼이 숨겨지므로 상태 변화를 바로 반영한다
            refreshFloatingOverlay()
        }

        /** 지금 상시 마이크 감시가 타이핑 때문에 멈춰 있는가 */
        fun isChatTypingPaused(): Boolean =
            ChatTypingPause.shouldPause(chatTypingPaused, chatTypingAt, SystemClock.elapsedRealtime())

        /** 1.0.85 — 앱 포그라운드/타이핑 변화 때 앱 모양 플로팅 버튼 표시를 다시 맞춘다 (NOX 앱 포그라운드에서는 숨김) */
        fun refreshFloatingOverlay() {
            runningInstance?.mainHandler?.post {
                runningInstance?.overlay?.render(FloatingVoiceUi.state)
            }
        }

        /** 1.0.71 — 서비스 내부 연속 음성통화가 진행 중인지 (MainActivity 가 listenRequests 를 무시하는 데 쓴다) */
        fun isContinuousCallActive(): Boolean = runningInstance?.callActive == true

        /** 1.0.74 — 앱이 듣기를 시작할 때 상시 감시 AudioRecord 를 폴링 없이 즉시 놓게 한다 (마이크 이중 점유 제거) */
        fun yieldMicForListen() {
            runningInstance?.releaseRecorderNow()
        }

        /** 1.0.71 — 플로팅 패널(액티비티·오버레이)에서 통화 시작을 요청한다. 서비스가 없으면 false */
        fun startCallFromUi(query: String = ""): Boolean {
            val inst = runningInstance ?: return false
            inst.mainHandler.post { inst.startExternalCall(query) }
            return true
        }

        /** 1.0.71 — 플로팅 패널 닫기 버튼 */
        fun stopCallFromUi() {
            runningInstance?.postStopCall(closeFloating = true)
        }

        /** 1.0.71 — 플로팅 패널 일시정지/재개 */
        fun togglePauseFromUi() {
            runningInstance?.postTogglePause()
        }

        /** 설정과 마이크 권한을 보고 서비스를 켜거나 끈다 (이미 켜져 있으면 유지하고 알림만 갱신) */
        fun sync(context: Context) {
            val app = context.applicationContext as? NexusApp ?: return
            val s = app.settings
            val keep = ContinuousVoiceFlow.shouldKeepService(s.alwaysOnVoice, s.floatingCallButton) || s.floatingButtonEnabled
            // 상시 마이크는 마이크 권한 필요, 플로팅 버튼만 켜면 마이크 없이도 서비스 유지
            val canRun = if (s.alwaysOnVoice) micGranted(context) else (s.floatingCallButton || s.floatingButtonEnabled)
            if (keep && canRun) {
                start(context)
                // 1.0.82 — 앱으로 돌아오면(MainActivity.onResume) 워치독과 알림을 바로 갱신해 영구 유지 상태를 확인한다
                runningInstance?.restartWatchdog()
                runningInstance?.refreshNotification()
                // 1.0.85 — 앱이 앞으로 나오면 앱 모양 플로팅 버튼을 숨기고, 뒤로 가면 다시 띄운다
                refreshFloatingOverlay()
            } else stop()
        }

        /**
         * 1.0.82 — 재부팅·업데이트(BootReceiver)처럼 앱 화면이 없는 시점에 상시 마이크 서비스를 자동 복구한다.
         *  - 상시 마이크가 켜져 있고 마이크 권한이 있을 때(또는 플로팅 호출 버튼)만 시도한다.
         *  - Android 15+ 부팅 직후 마이크 포그라운드 서비스 제한 등으로 막히면 예외를 삼키고 false 를 돌려준다.
         *    이 경우에도 다음에 앱을 열 때 MainActivity.onResume 의 sync() 가 다시 켠다.
         */
        fun restoreFromBackground(context: Context): Boolean {
            val app = context.applicationContext as? NexusApp ?: return false
            val s = app.settings
            if (!AlwaysOnKeep.shouldRestoreOnBoot(s.alwaysOnVoice, s.floatingCallButton, micGranted(context)) && !s.floatingButtonEnabled) return false
            val intent = Intent(context, AlwaysOnVoiceService::class.java)
            val fg = runCatching { ContextCompat.startForegroundService(context, intent) }.isSuccess
            if (fg) return true
            return runCatching { context.startService(intent) }.isSuccess
        }

        fun micGranted(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        @Volatile private var runningInstance: AlwaysOnVoiceService? = null

        /** 앱이 화면에 보일 때만 켠다. 이미 떠 있으면 다시 시작하지 않는다 */
        fun start(context: Context) {
            if (!NexusApp.isAppInForeground) return
            if (runningInstance?.loopJob?.isActive == true) return
            runCatching { context.startService(Intent(context, AlwaysOnVoiceService::class.java)) }
        }

        /** 실행 중이면 스스로 내려가게 한다. 아직 뜨는 중이면 onStartCommand 가 설정을 보고 내려간다 */
        fun stop() {
            runningInstance?.requestStopIfOff()
        }
    }
}
