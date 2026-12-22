package com.nexus.agent.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.nexus.agent.NexusApp
import com.nexus.agent.ui.MainActivity
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.0.50 — 서비스 종료 판단 순수 정책 (단위 테스트 대상).
 *  - [shouldStopAfterStart] : onStartCommand() 에서 startForeground() 를 마친 직후 남은 작업이 없으면 스스로 내려갈지
 *  - [canStop]              : stop() 이 도착했을 때 지금 포그라운드를 내려도 되는지 (startForeground 완료 + 활성 작업 0)
 */
internal object WorkStopPolicy {
    fun shouldStopAfterStart(active: Int): Boolean = active <= 0
    /** 작업 하나가 끝난 뒤의 활성 수. 절대 음수가 되지 않는다 */
    fun release(active: Int): Int = (active - 1).coerceAtLeast(0)
    fun canStop(active: Int, foregroundStarted: Boolean): Boolean = foregroundStarted && active <= 0
}

/**
 * 1.0.49 — AI 응답 생성·스트리밍·TTS·자동화 작업이 진행되는 동안 포그라운드(dataSync) 서비스로 유지한다.
 *
 * 사용자가 답변을 기다리는 중에 다른 앱(유튜브·크롬·카톡 등)을 열어도 안드로이드 OS 가 프로세스를
 * 얼려(App Standby / cached process freeze) 네트워크 소켓·코루틴·TTS 재생이 멈추지 않게 한다.
 *  - 작업을 시작할 때 [start], 완전히 끝났을 때(finally) [stop] 을 호출한다.
 *  - 여러 작업(대화방별 응답·자동화 팀)이 동시에 돌아도 참조 카운트로 관리해 마지막 작업이 끝날 때만 내린다.
 *  - 모든 호출을 runCatching 으로 감싸 어떤 기기에서도 크래시하지 않는다.
 *
 * 1.0.50 — OS 강제 종료(ForegroundServiceDidNotStartInTimeException · ForegroundServiceStartNotAllowedException) 원천 차단:
 *  - 외부에서 서비스를 강제로 내리는 호출을 완전히 제거했다. startForegroundService() 직후 startForeground() 가
 *    불리기 전에 서비스가 내려가면 OS 가 "did not then call startForeground()" 로 프로세스를 즉사시킨다.
 *  - onStartCommand() 진입 즉시 **무조건 먼저** startForeground() 를 호출하고, 그 뒤 활성 작업이 0 이면
 *    그때 stopForeground(STOP_FOREGROUND_REMOVE) + stopSelf() 로 스스로 내려간다.
 *  - stop() 은 activeCount 만 감소시키고, 0 이 되면 실행 중인 인스턴스(runningInstance)의 requestStopIfIdle() 이
 *    메인 스레드에서 startForeground() 완료를 확인한 뒤 스스로 내려간다. 인스턴스가 아직 안 떴으면 onStartCommand 가 처리.
 *  - 앱 UI 가 실제 포그라운드(NexusApp.isAppInForeground)일 때만 startForegroundService() 를 호출해
 *    백그라운드(알림 브리핑·예약 작업 등)에서 불려 ForegroundServiceStartNotAllowedException 이 나는 것을 막는다.
 *
 * 1.0.52 — 남아 있던 강제 종료 경로 제거:
 *  - 시작을 startService() 로 바꿨다. 앱이 화면에 보일 때는 startService() 만으로 충분하고, 이 경로에는
 *    "몇 초 안에 startForeground() 를 부르지 않으면 앱을 죽인다"는 OS 규칙 자체가 적용되지 않는다.
 *    메인 스레드가 잠깐 막히거나 시작·종료가 겹쳐도 ForegroundServiceDidNotStartInTimeException 이 날 수 없다.
 *  - stopSelf() 대신 stopSelfResult(마지막 startId) 를 써서, 종료 직전에 새 작업이 들어오면 내려가지 않는다.
 *  - 활성 작업 수가 음수로 내려가 다음 작업 때 서비스가 바로 꺼지던 문제를 고쳤다.
 *  - Android 15 의 dataSync 6시간 제한(onTimeout)이 오면 스스로 내려간다 (안 내려가면 OS 가 앱을 죽인다).
 */
class AgentWorkService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var foregroundStarted = false
    /** 1.0.52 — 마지막으로 받은 시작 번호. 이보다 새 시작 요청이 대기 중이면 OS 가 종료를 거절한다 */
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        runningInstance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: "작업 실행 중…"
        // 1.0.50 — OS 규칙: startForegroundService() 로 시작된 서비스는 onStartCommand 진입 즉시 startForeground() 를
        // 먼저 불러야 한다. 작업이 0.1~1초 만에 끝나 activeCount 가 0 이어도 여기서는 무조건 startForeground() 부터 호출한다.
        foregroundStarted = runCatching {
            val n = buildNotification(text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, n)
            }
        }.isSuccess
        runningInstance = this
        lastStartId = startId
        if (!foregroundStarted) {
            // 포그라운드 전환이 거부됐으면(백그라운드 전환 직후·시간 한도 소진) 일반 서비스로 남아 있지 않고 바로 내려간다
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        // startForeground() 를 마친 뒤에야 활성 작업이 0 인지 보고 스스로 내려간다
        if (WorkStopPolicy.shouldStopAfterStart(activeCount.get())) requestStopIfIdle()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        foregroundStarted = false
        if (runningInstance === this) runningInstance = null
        super.onDestroy()
    }

    /** stop() 으로 활성 작업이 0 이 됐을 때 메인 스레드에서 안전하게 포그라운드를 내리고 서비스를 종료한다 */
    fun requestStopIfIdle() {
        mainHandler.post {
            if (!WorkStopPolicy.canStop(activeCount.get(), foregroundStarted)) return@post
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            foregroundStarted = false
            stopSelfResult(lastStartId)
        }
    }

    /** 1.0.52 — Android 15(API 35)+ dataSync 시간 한도. 여기서 내려가지 않으면 OS 가 앱을 강제 종료한다 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        foregroundStarted = false
        stopSelf()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(CHANNEL_ID, "백그라운드 작업", NotificationManager.IMPORTANCE_LOW)
            ch.description = "다른 앱을 열어도 AI 응답·음성·자동화 작업이 멈추지 않도록 유지합니다."
            ch.setShowBadge(false)
            ch.setSound(null, null)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("NOX 작업 중")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pi)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "nox_agent_work"
        const val NOTIF_ID = 41049
        const val EXTRA_TEXT = "work_text"
        private val activeCount = AtomicInteger(0)

        @Volatile private var runningInstance: AgentWorkService? = null

        /**
         * 작업 시작 — 중첩 호출되면 카운트만 올리고 알림 문구를 갱신한다.
         * 1.0.50 — 앱 UI 가 실제 포그라운드일 때만 서비스를 시작한다.
         *          백그라운드에서 부르면 Android 12+ 에서 ForegroundServiceStartNotAllowedException 으로 OS 가 프로세스를 죽인다.
         *          건너뛴 경우에도 카운트는 올려 두어 짝이 되는 stop() 과 균형을 맞춘다 (서비스 인스턴스가 없으면 그냥 0 으로 돌아온다).
         */
        fun start(context: Context, text: String = "답변 생성 중…") {
            // 카운트는 짝이 되는 stop() 이 내린다. 시작에 실패해도 여기서 다시 내리지 않는다 (이중 감소 방지)
            activeCount.incrementAndGet()
            if (!NexusApp.isAppInForeground) return
            runCatching {
                context.startService(Intent(context, AgentWorkService::class.java).putExtra(EXTRA_TEXT, text))
            }
        }

        /**
         * 작업 종료 — 남은 작업이 없을 때만 실행 중인 서비스가 스스로 내려간다.
         * 1.0.50 — 여기서 서비스를 직접 내리는 외부 호출은 하지 않는다 (startForeground 전에 내려가면 OS 가 프로세스를 즉사시킴).
         */
        fun stop(context: Context) {
            runCatching {
                val left = activeCount.updateAndGet { WorkStopPolicy.release(it) }
                if (left == 0) runningInstance?.requestStopIfIdle()
            }
        }

        /** 현재 활성 작업 수 (테스트용) */
        fun activeCount(): Int = activeCount.get()
    }
}
