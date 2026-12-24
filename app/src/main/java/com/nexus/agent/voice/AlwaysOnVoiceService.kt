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
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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
import com.nexus.agent.ui.MainActivity
import com.nexus.agent.data.CrashLog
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
    const val COOLDOWN_MS = 6_000L
    /** 1.0.65 — 호출어 확인용 1회 음성인식 최대 대기 (2.8초는 "헤이 녹스" 중간에 끊겨 4.2초로 늘림) */
    const val WAKE_WORD_LISTEN_TIMEOUT_MS = 4_200L
    /** 1.0.56 — 호출어가 아니었을 때 잠깐 쉬었다가 절전 감시로 돌아가는 간격 */
    const val NON_WAKE_COOLDOWN_MS = 900L
    /** 1.0.65 — 호출어 경로에서 1.2초를 다 녹음하지 않고 지속음만 짧게 확인하는 시간 (0.25~0.35초) */
    const val SHORT_CONFIRM_MS = 300L
    /** 1.0.65 — 짧은 조각에서 화자 비교에 유효(발화) 프레임이 이만큼은 있어야 판단한다 */
    const val MIN_SHORT_FRAMES = 2
    /** 16-bit PCM 조각의 음압 dB (0~96 스케일 · 조용한 방 ~35, 보통 말소리 ~65~75) */
    const val DB_SCALE_MAX = 96.0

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
    fun shortSpeakerMatches(similarity: Float?, hasProfile: Boolean, validFrames: Int, threshold: Float = MIN_SIMILARITY): Boolean =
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
    /** 1.0.67 — 호출어 음향 템플릿 매칭 기준 (이 이상이고 화자 유사도도 MIN_SIMILARITY 이상이면 즉시 깨운다) */
    const val TEMPLATE_MATCH_THRESHOLD = 0.72f

    fun ringSamples(sampleRate: Int = SAMPLE_RATE, ringMs: Long = RING_BUFFER_MS): Int =
        (sampleRate * ringMs / 1000L).toInt().coerceAtLeast(1600)

    fun preTriggerSamples(sampleRate: Int = SAMPLE_RATE, preMs: Long = PRE_TRIGGER_MS): Int =
        (sampleRate * preMs / 1000L).toInt().coerceAtLeast(400)

    fun postTriggerSamples(sampleRate: Int = SAMPLE_RATE, postMs: Long = POST_TRIGGER_MS): Int =
        (sampleRate * postMs / 1000L).toInt().coerceAtLeast(800)

    /**
     * 1.0.67 — 1차 빠른 깨우기 판정 (SpeechRecognizer 없이 즉시 · 화면 꺼짐·백그라운드에서도 동작).
     *  - 내 목소리 프로필이 있고, 화자 유사도가 기준 이상이며, 호출어 템플릿 유사도가 기준 이상일 때만 true.
     */
    fun fastWakeAllowed(
        speakerSimilarity: Float?,
        templateSimilarity: Float?,
        hasProfile: Boolean,
        speakerThreshold: Float = MIN_SIMILARITY,
        templateThreshold: Float = TEMPLATE_MATCH_THRESHOLD,
    ): Boolean =
        hasProfile && speakerSimilarity != null && speakerSimilarity >= speakerThreshold &&
            templateSimilarity != null && templateSimilarity >= templateThreshold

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
        speakerSimilarity < MIN_SIMILARITY -> "다른 목소리 (화자 ${(speakerSimilarity * 100).toInt()}%)"
        templateSimilarity == null -> "호출어 구간을 찾지 못했어요"
        templateSimilarity < TEMPLATE_MATCH_THRESHOLD -> "호출어 유사도 부족 (${(templateSimilarity * 100).toInt()}%) / 기준 ${(TEMPLATE_MATCH_THRESHOLD * 100).toInt()}%"
        else -> "호출어 템플릿 일치"
    }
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
        if (intent?.action == ACTION_STOP) settings.alwaysOnVoice = false
        if (!foreground || !settings.alwaysOnVoice) {
            shutDown()
            return START_NOT_STICKY
        }
        acquirePartialWakeLock()
        if (loopJob?.isActive != true) loopJob = scope.launch { runLoop() }
        // 1.0.56 — 앱을 꺼도(최근 앱 목록에서 스와이프) 상시 대기가 살아 있게 START_STICKY
        return START_STICKY
    }

    /** 1.0.56 — 앱을 최근 앱 목록에서 꺼내도 상시 대기 설정이 켜져 있고 마이크 권한이 있으면 서비스를 유지·재연결한다 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        val keep = runCatching {
            (application as NexusApp).settings.alwaysOnVoice && micGranted(this)
        }.getOrDefault(false)
        if (keep) {
            mainHandler.post {
                runCatching { startService(Intent(this, AlwaysOnVoiceService::class.java)) }
            }
        }
    }

    /** 스스로 내려간다. 그 사이 새 시작 요청이 들어왔으면 stopSelfResult 가 거절돼 계속 실행된다 */
    private fun shutDown() {
        loopJob?.cancel()
        loopJob = null
        releasePartialWakeLock()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelfResult(lastStartId)
    }

    /** 1.0.56 — 화면 꺼짐 상태에서도 200ms 절전 감시·음성인식이 잠들지 않게 한다 */
    private fun acquirePartialWakeLock() {
        if (partialWakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NOX:alwaysOnVoice")
            lock.setReferenceCounted(false)
            lock.acquire()
            partialWakeLock = lock
        }
    }

    private fun releasePartialWakeLock() {
        runCatching { partialWakeLock?.let { if (it.isHeld) it.release() } }
        partialWakeLock = null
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
            val on = runCatching { (application as NexusApp).settings.alwaysOnVoice && micGranted(this) }.getOrDefault(false)
            if (!on) shutDown()
        }
    }

    /** 다른 기능(음성 인식·통화)이 마이크를 쓰는 동안에는 녹음기를 놓아 준다 */
    private fun releaseRecorder() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        runCatching { r.release() }
    }

    override fun onDestroy() {
        if (runningInstance === this) runningInstance = null
        loopJob?.cancel()
        scope.cancel()
        releaseRecorder()
        releasePartialWakeLock()
        super.onDestroy()
    }

    private suspend fun runLoop() {
        val app = application as NexusApp
        val pollLen = WakeGate.pollSamples()
        val shortLen = WakeGate.shortConfirmSamples()
        // 1.0.67 — 최근 1.8초 PCM 을 계속 보관하는 상시 링버퍼 (직전 0.5초 + 직후 1.0초를 잘림 없이 확보)
        val ring = RingBuffer(WakeGate.ringSamples())
        var lastRecorder: AudioRecord? = null
        while (currentCoroutineContext().isActive) {
            if (!app.settings.alwaysOnVoice) {
                requestStopIfOff()
                return
            }
            // 앱이 말하는 중 · 에이전트 작업 중 · 이미 듣는 중이면 마이크를 겹치지 않고 쉰다
            if (app.speaker.speaking.value || app.agent.state.value.running || MainActivity.listeningActive || app.voiceCallActive) {
                releaseRecorder()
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
            if (rec !== lastRecorder) {
                // 새로 연 마이크 — 이전 마이크 시절의 낡은 오디오가 섞이지 않게 링버퍼를 비운다
                ring.clear()
                lastRecorder = rec
            }
            // ── 절전 대기: 200ms 음압(dB)만 확인하면서 링버퍼에는 항상 최근 1.8초를 보관 ──
            val poll = ShortArray(pollLen)
            val n = runCatching { rec.read(poll, 0, pollLen) }.getOrDefault(0)
            if (n <= 0) {
                delay(200L)
                continue
            }
            ring.write(poll, 0, n)
            val db = WakeGate.dbOf(poll, 0, n)
            if (!WakeGate.isWake(db, app.settings.wakeDbThreshold)) continue

            val settings = app.settings
            if (settings.wakeWordEnabled) {
                val profile = app.voiceProfile.load()
                // ── 1.0.67 — 1차 빠른 깨우기: 등록된 호출어 음향 템플릿이 있으면 링버퍼의 직전 0.5초 +
                //    후속 1.0초를 늘려 가며 화자 유사도 + 호출어 템플릿 유사도를 검사하고, 기준을 넘으면
                //    SpeechRecognizer 응답을 기다리지 않고 바로 wakeApp() 한다 (화면 꺼짐·백그라운드에서도 동작) ──
                if (profile != null && profile.wakeTemplates.isNotEmpty()) {
                    val pre = WakeGate.preTriggerSamples()
                    val postLen = WakeGate.postTriggerSamples()
                    val chunk = ShortArray(pollLen)
                    var post = 0
                    var fastWoke = false
                    var lastSpeaker: Float? = null
                    var lastTemplate: Float? = null
                    while (post < postLen && currentCoroutineContext().isActive) {
                        val got = runCatching { rec.read(chunk, 0, minOf(pollLen, postLen - post)) }.getOrDefault(0)
                        if (got <= 0) break
                        ring.write(chunk, 0, got)
                        post += got
                        val window = ring.snapshotLast(pre + post)
                        val sample = VoiceProfileCalc.extract(window, WakeGate.SAMPLE_RATE)
                        val speaker = if (sample.frames > 0) VoiceProfileCalc.similarity(sample, profile) else null
                        val template = VoiceProfileCalc.templateSimilarity(window, profile)
                        lastSpeaker = speaker
                        lastTemplate = template
                        if (WakeGate.fastWakeAllowed(speaker, template, hasProfile = true)) {
                            releaseRecorder()
                            WakeDiag.record(
                                WakeDiagnostics(
                                    atMillis = System.currentTimeMillis(), db = db,
                                    speakerSimilarity = speaker, templateSimilarity = template,
                                    result = WakeDiag.RESULT_WOKE_TEMPLATE, reason = WakeGate.fastWakeReason(speaker, template, true),
                                )
                            )
                            if (app.settings.alwaysOnVoice) wakeApp("")
                            fastWoke = true
                            break
                        }
                    }
                    if (fastWoke) {
                        delay(WakeGate.COOLDOWN_MS)
                        continue
                    }
                    // 템플릿만으로 애매하거나 실패 → 왜 안 깨웠는지 진단을 남기고 기존 음성인식 확인으로 넘어간다
                    val reason = WakeGate.fastWakeReason(lastSpeaker, lastTemplate, hasProfile = true)
                    if (!WakeGate.shouldConfirmWithRecognizer(lastSpeaker, hasProfile = true, hasWakeTemplate = true)) {
                        WakeDiag.record(
                            WakeDiagnostics(
                                atMillis = System.currentTimeMillis(), db = db,
                                speakerSimilarity = lastSpeaker, templateSimilarity = lastTemplate,
                                result = WakeDiag.RESULT_OTHER_SPEAKER, reason = reason,
                            )
                        )
                        delay(WakeGate.NON_WAKE_COOLDOWN_MS)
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

                // ── 1.0.65/1.0.67 — 호출어 경로: 1.2초를 다 녹음하지 않고 0.3초만 지속음을 확인한 뒤
                //    바로 녹음기를 놓아 SpeechRecognizer 가 "헤이 녹스" 첫 마디부터 듣게 한다 ──
                val confirm = ShortArray(shortLen)
                var filled = minOf(n, shortLen)
                System.arraycopy(poll, 0, confirm, 0, filled)
                while (filled < shortLen && currentCoroutineContext().isActive) {
                    val want = minOf(pollLen, shortLen - filled)
                    val got = runCatching { rec.read(confirm, filled, want) }.getOrDefault(0)
                    if (got <= 0) break
                    filled += got
                }
                releaseRecorder()
                // 짧은 조각 화자 확인: 유효 프레임이 잡혔는데 유사도가 낮으면 타인으로 보고 호출어 인식도 하지 않는다
                val allowed = if (profile != null) {
                    val sample = VoiceProfileCalc.extract(confirm.copyOf(filled), WakeGate.SAMPLE_RATE)
                    val similarity = VoiceProfileCalc.similarity(sample, profile)
                    WakeGate.shortSpeakerMatches(similarity, hasProfile = true, validFrames = sample.frames)
                } else true
                var woke = false
                if (allowed) {
                    // 마이크 충돌을 막기 위해 AudioRecord 를 먼저 놓은 뒤 메인 스레드에서 짧게 1회 인식한다
                    val check = listenForWakeWord(settings.wakeWord)
                    if (check != null) {
                        if (app.settings.alwaysOnVoice) wakeApp(check.query)
                        WakeDiag.record(
                            WakeDiagnostics(
                                atMillis = System.currentTimeMillis(), db = db,
                                result = WakeDiag.RESULT_WOKE_RECOGNIZER, heard = check.heard,
                            )
                        )
                        woke = true
                    } else if (profile != null && profile.wakeTemplates.isNotEmpty()) {
                        WakeDiag.record(
                            WakeDiagnostics(
                                atMillis = System.currentTimeMillis(), db = db,
                                result = WakeDiag.RESULT_RECOGNIZER_FAIL,
                                reason = "음성인식이 호출어를 알아듣지 못했어요",
                            )
                        )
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
            if (WakeGate.speakerMatches(similarity, hasProfile = profile != null)) {
                // 호출어 확인을 끄면 예전처럼 바로 깨운다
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

    /** 호출어 확인 결과 (들은 문장 · 호출어 뒤에 이어진 명령) */
    private data class WakeWordCheck(val heard: String, val query: String)

    /**
     * 1.0.56 — 메인 스레드에서 짧은 1회 [SpeechRecognizer] 인식으로 호출어 포함 여부를 확인한다.
     *  - 부분 결과([RecognizerIntent.EXTRA_PARTIAL_RESULTS])에 호출어가 잡히는 즉시 마치고,
     *    호출어 뒤에 말이 이어졌으면 그 문장을 [WakeWordCheck.query] 로 돌려준다.
     *  - 타임아웃·오류·미지원 기기면 무한 대기하지 않고 인식기를 정리(destroy)한 뒤 null 을 돌려준다.
     */
    private suspend fun listenForWakeWord(wakeWord: String): WakeWordCheck? = withContext(Dispatchers.Main) {
        val word = WakeWordMatcher.effectiveWakeWord(wakeWord)
        if (!runCatching { SpeechRecognizer.isRecognitionAvailable(this@AlwaysOnVoiceService) }.getOrDefault(false)) {
            return@withContext null
        }
        suspendCancellableCoroutine { cont ->
            val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(this@AlwaysOnVoiceService) }.getOrNull()
            if (recognizer == null) {
                if (cont.isActive) cont.resume(null)
                return@suspendCancellableCoroutine
            }
            val finished = AtomicBoolean(false)
            lateinit var timeout: Runnable
            fun finish(result: WakeWordCheck?) {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(timeout)
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
                if (cont.isActive) cont.resume(result)
            }
            timeout = Runnable { finish(null) }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { finish(null) }
                override fun onResults(results: Bundle?) {
                    val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    finish(
                        if (WakeWordMatcher.matches(text, word)) WakeWordCheck(text, WakeWordMatcher.stripWakeWord(text, word))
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
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_100L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            }
            val started = runCatching { recognizer.startListening(intent) }.isSuccess
            if (!started) {
                finish(null)
                return@suspendCancellableCoroutine
            }
            mainHandler.postDelayed(timeout, WakeGate.WAKE_WORD_LISTEN_TIMEOUT_MS)
            cont.invokeOnCancellation { mainHandler.post { finish(null) } }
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

    private fun wakeApp(initialQuery: String = "") {
        mainHandler.post { wakeAppOnMain(initialQuery) }
    }

    /**
     * 1.0.56 — 화면 밖(홈·다른 앱·화면 꺼짐·잠금 화면)에서 호출어로 깨울 때:
     *  - 먼저 잠깐 화면을 밝히고(SCREEN_BRIGHT_WAKE_LOCK + ACQUIRE_CAUSES_WAKEUP) ACTION_WAKE 인텐트로 MainActivity 를 올린다.
     *  - 앱이 앞에 있거나 '다른 앱 위에 표시' 권한이 있으면 그대로 끝낸다.
     *  - 권한 없이 백그라운드인데 액티비티가 뜨지 않으면, 명령이 함께 들어온 경우 백그라운드에서 바로 agent 에 질문을 보내
     *    목소리(TTS)로 답하고, 잠금 화면·꺼진 화면에서도 열 수 있게 고우선순위 전체 화면 인텐트 알림을 띄운다.
     */
    private fun wakeAppOnMain(initialQuery: String = "") {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_WAKE
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (initialQuery.isNotBlank()) putExtra(EXTRA_INITIAL_QUERY, initialQuery)
        }
        val app = application as? NexusApp
        val canOverlay = runCatching { android.provider.Settings.canDrawOverlays(this) }.getOrDefault(false)
        val inForeground = NexusApp.isAppInForeground
        wakeScreenUpTo()
        val launchedAt = SystemClock.elapsedRealtime()
        val launched = runCatching { startActivity(intent) }.isSuccess
        if ((inForeground || canOverlay) && launched) return
        // 화면 밖 + 오버레이 권한 없음: 액티비티가 실제로 떴는지 잠시 뒤 확인한다
        mainHandler.postDelayed({
            val handled = MainActivity.lastWakeHandledAt >= launchedAt || NexusApp.isAppInForeground
            if (handled) return@postDelayed
            if (initialQuery.isNotBlank() && app != null) {
                // 앱을 못 띄워도 호출어 뒤 명령은 백그라운드에서 바로 처리해 TTS 로 대답한다
                runCatching { app.agent.submit(initialQuery) }
            }
            showWakeNotification(initialQuery)
        }, WAKE_FALLBACK_DELAY_MS)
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
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this, 2, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val word = runCatching { (application as NexusApp).settings.wakeWord }.getOrDefault(WakeWordMatcher.DEFAULT_WAKE_WORD)
        val text = if (initialQuery.isNotBlank()) initialQuery else "호출어 '$word' 를 들었어요 · 눌러서 바로 말하기"
        val n = NotificationCompat.Builder(this, WAKE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("NOX 호출됨")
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
        val threshold = s?.wakeDbThreshold ?: 52
        val text = WakeGate.notificationText(
            thresholdDb = threshold,
            wakeWordEnabled = s?.wakeWordEnabled ?: true,
            wakeWord = s?.wakeWord ?: WakeWordMatcher.DEFAULT_WAKE_WORD,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("NOX 상시 대기 중")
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
        const val CHANNEL_ID = "nox_always_on"
        const val NOTIF_ID = 41041
        /** 1.0.56 — 화면 밖 호출 깨우기 알림 채널·ID·폴백 지연·화면 밝힘 시간 */
        const val WAKE_CHANNEL_ID = "nox_wake_call"
        const val WAKE_NOTIF_ID = 41056
        const val WAKE_FALLBACK_DELAY_MS = 1_500L
        const val SCREEN_WAKE_MS = 5_000L

        /** 설정과 마이크 권한을 보고 서비스를 켜거나 끈다 (이미 켜져 있으면 유지하고 알림만 갱신) */
        fun sync(context: Context) {
            val app = context.applicationContext as? NexusApp ?: return
            if (app.settings.alwaysOnVoice && micGranted(context)) {
                start(context)
                runningInstance?.refreshNotification()
            } else stop()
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
