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
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nexus.agent.ui.MainActivity
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.0.49 — AI 응답 생성·스트리밍·TTS·자동화 작업이 진행되는 동안 포그라운드(dataSync) 서비스로 유지한다.
 *
 * 사용자가 답변을 기다리는 중에 다른 앱(유튜브·크롬·카톡 등)을 열어도 안드로이드 OS 가 프로세스를
 * 얼려(App Standby / cached process freeze) 네트워크 소켓·코루틴·TTS 재생이 멈추지 않게 한다.
 *  - 작업을 시작할 때 [start], 완전히 끝났을 때(finally) [stop] 을 호출한다.
 *  - 여러 작업(대화방별 응답·자동화 팀)이 동시에 돌아도 참조 카운트로 관리해 마지막 작업이 끝날 때만 내린다.
 *  - 알림 권한(POST_NOTIFICATIONS)이 없어도 startForegroundService + startForeground 는 동작하며,
 *    모든 호출을 runCatching 으로 감싸 어떤 기기에서도 크래시하지 않는다.
 */
class AgentWorkService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT)?.takeIf { it.isNotBlank() } ?: "작업 실행 중…"
        runCatching {
            val n = buildNotification(text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, n)
            }
        }
        return START_NOT_STICKY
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

        /** 작업 시작 — 중첩 호출되면 카운트만 올리고 알림 문구를 갱신한다 */
        fun start(context: Context, text: String = "답변 생성 중…") {
            runCatching {
                activeCount.incrementAndGet()
                val intent = Intent(context, AgentWorkService::class.java).putExtra(EXTRA_TEXT, text)
                ContextCompat.startForegroundService(context, intent)
            }
        }

        /** 작업 종료 — 남은 작업이 없을 때만 서비스를 내린다 */
        fun stop(context: Context) {
            runCatching {
                val left = activeCount.decrementAndGet().coerceAtLeast(0)
                if (left == 0) context.stopService(Intent(context, AgentWorkService::class.java))
            }
        }

        /** 현재 활성 작업 수 (테스트용) */
        fun activeCount(): Int = activeCount.get()
    }
}
