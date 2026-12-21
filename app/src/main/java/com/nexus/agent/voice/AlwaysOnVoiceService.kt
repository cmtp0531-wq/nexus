package com.nexus.agent.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nexus.agent.NexusApp
import com.nexus.agent.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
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
    const val MIN_SIMILARITY = 0.62f
    const val COOLDOWN_MS = 6_000L
    /** 16-bit PCM 조각의 음압 dB (0~96 스케일 · 조용한 방 ~35, 보통 말소리 ~65~75) */
    const val DB_SCALE_MAX = 96.0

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

    /** 감지 폴링 한 번에 읽을 샘플 수 (200ms) */
    fun pollSamples(sampleRate: Int = SAMPLE_RATE, pollMs: Long = POLL_MS): Int =
        (sampleRate * pollMs / 1000L).toInt().coerceAtLeast(160)

    /** 화자 분석용으로 모을 샘플 수 (1.2초) */
    fun captureSamples(sampleRate: Int = SAMPLE_RATE, captureMs: Long = CAPTURE_MS): Int =
        (sampleRate * captureMs / 1000L).toInt().coerceAtLeast(1600)
}

/**
 * 1.0.41 — 상시 음성 대기 포그라운드 서비스.
 *  - 포그라운드 알림을 띄우고 저전력 루프를 돈다.
 *  - 큰 소리 → 1.2초 캡처 → 화자 프로필 대조 → 통과 시 MainActivity 를 깨워 즉시 듣기 시작.
 */
class AlwaysOnVoiceService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    @Volatile private var recorder: AudioRecord? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        runCatching { startForeground(NOTIF_ID, buildNotification()) }
        if (loopJob?.isActive != true) loopJob = scope.launch { runLoop() }
        return START_STICKY
    }

    override fun onDestroy() {
        loopJob?.cancel()
        scope.cancel()
        val r = recorder
        recorder = null
        if (r != null) {
            runCatching { r.stop() }
            runCatching { r.release() }
        }
        super.onDestroy()
    }

    private suspend fun runLoop() {
        val app = application as NexusApp
        val pollLen = WakeGate.pollSamples()
        val capLen = WakeGate.captureSamples()
        while (currentCoroutineContext().isActive) {
            if (!app.settings.alwaysOnVoice) {
                stopSelf()
                return
            }
            // 앱이 말하는 중 · 에이전트 작업 중 · 이미 듣는 중이면 마이크를 겹치지 않고 쉰다
            if (app.speaker.speaking.value || app.agent.state.value.running || MainActivity.listeningActive) {
                delay(300L)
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
            // ── 절전 대기: 200ms 음압(dB)만 확인 ──
            val poll = ShortArray(pollLen)
            val n = runCatching { rec.read(poll, 0, pollLen) }.getOrDefault(0)
            if (n <= 0) {
                delay(200L)
                continue
            }
            val db = WakeGate.dbOf(poll, 0, n)
            if (!WakeGate.isWake(db, app.settings.wakeDbThreshold)) continue

            // ── 큰 소리 감지: 1.2초를 모아 화자(내 목소리)인지 비교 ──
            val capture = ShortArray(capLen)
            var filled = minOf(n, capLen)
            System.arraycopy(poll, 0, capture, 0, filled)
            while (filled < capLen && currentCoroutineContext().isActive) {
                val want = minOf(pollLen, capLen - filled)
                val got = runCatching { rec.read(capture, filled, want) }.getOrDefault(0)
                if (got <= 0) break
                filled += got
            }
            val profile = app.voiceProfile.load()
            val similarity = if (profile != null) {
                val sample = VoiceProfileCalc.extract(capture.copyOf(filled), WakeGate.SAMPLE_RATE)
                VoiceProfileCalc.similarity(sample, profile)
            } else null
            if (WakeGate.speakerMatches(similarity, hasProfile = profile != null)) {
                if (app.settings.alwaysOnVoice) wakeApp()
                delay(WakeGate.COOLDOWN_MS)
            }
        }
    }

    private fun ensureRecorder(): AudioRecord? {
        recorder?.let { r -> if (r.recordingState == AudioRecord.RECORDSTATE_RECORDING) return r }
        runCatching { recorder?.release() }
        recorder = null
        val sr = WakeGate.SAMPLE_RATE
        val minBuf = runCatching {
            AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        }.getOrDefault(sr * 2).coerceAtLeast(sr * 2)
        val r = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2,
            )
        }.getOrNull() ?: return null
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { r.release() }
            return null
        }
        runCatching { r.startRecording() }
        recorder = r
        return r
    }

    private fun wakeApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_WAKE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        runCatching { startActivity(intent) }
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
        val threshold = runCatching { (application as NexusApp).settings.wakeDbThreshold }.getOrDefault(52)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("NOX 상시 대기 중")
            .setContentText("조용할 땐 절전 대기 · ${threshold}dB 이상 말하면 바로 듣고 답해요")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .addAction(0, "끄기", stop)
            .build()
    }

    companion object {
        const val ACTION_WAKE = "com.nexus.agent.action.VOICE_WAKE"
        const val ACTION_STOP = "com.nexus.agent.action.ALWAYS_ON_STOP"
        const val CHANNEL_ID = "nox_always_on"
        const val NOTIF_ID = 41041

        /** 설정과 마이크 권한을 보고 서비스를 켜거나 끈다 (이미 켜져 있으면 그대로) */
        fun sync(context: Context) {
            val app = context.applicationContext as? NexusApp ?: return
            val micOk = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (app.settings.alwaysOnVoice && micOk) start(context) else stop(context)
        }

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, AlwaysOnVoiceService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, AlwaysOnVoiceService::class.java)) }
        }
    }
}
