package com.nexus.agent.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.nexus.agent.NexusApp
import com.nexus.agent.data.PluginRegistry
import com.nexus.agent.data.Schedule
import com.nexus.agent.data.ScheduleMath
import com.nexus.agent.data.ScheduleStore
import com.nexus.agent.voice.AlwaysOnVoiceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 1.0.23 — 예약 작업 알람 (AlarmManager + BroadcastReceiver + 알림).
 * 지정 시각에 깨워 NOX 가 예약 프롬프트를 백그라운드에서 실행하고 결과를 대화방(세션)에 남긴다.
 */
object ScheduleAlarm {
    const val CHANNEL_ID = "nexus_schedules"
    const val ACTION_FIRE = "com.nexus.agent.action.SCHEDULE_FIRE"
    const val EXTRA_ID = "schedule_id"

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            val ch = NotificationChannel(CHANNEL_ID, "예약 작업", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "정해 둔 시각에 실행되는 NOX 예약 작업 알림"
            }
            nm.createNotificationChannel(ch)
        }
    }

    fun pendingIntent(ctx: Context, id: Long): PendingIntent {
        val i = Intent(ctx, ScheduleReceiver::class.java).apply {
            action = ACTION_FIRE
            putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getBroadcast(ctx, id.toInt(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(ctx: Context, s: Schedule) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = pendingIntent(ctx, s.id)
        am.cancel(pi)
        if (!s.enabled || s.nextRunAt <= 0L) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, s.nextRunAt, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, s.nextRunAt, pi)
            }
        }.onFailure {
            runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, s.nextRunAt, pi) }
        }
    }

    fun cancel(ctx: Context, id: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        runCatching { am.cancel(pendingIntent(ctx, id)) }
    }

    /** 앱을 다시 켜거나 재부팅했을 때 켜진 예약을 모두 다시 건다. */
    fun rescheduleAll(ctx: Context, store: ScheduleStore) {
        val now = System.currentTimeMillis()
        store.items.value.forEach { s ->
            if (!s.enabled) return@forEach
            val next = if (s.nextRunAt > now) s.nextRunAt else (ScheduleMath.nextRun(s, now) ?: 0L)
            val fixed = if (next != s.nextRunAt) s.copy(nextRunAt = next) else s
            if (fixed.nextRunAt != s.nextRunAt) store.update(fixed)
            if (fixed.nextRunAt > now) schedule(ctx, fixed)
        }
    }

    fun notify(ctx: Context, notifId: Int, title: String, text: String) {
        runCatching {
            // 1.0.94 — Android 13+ 는 POST_NOTIFICATIONS 권한이 없으면 notify 가 조용히 무시된다
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            ensureChannel(ctx)
            val nm = NotificationManagerCompat.from(ctx)
            val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text.take(400)))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            nm.notify(notifId, n)
        }
    }

    /** 웹훅 플러그인이 켜져 있고 주소가 있으면 예약 결과를 POST 한다. */
    fun sendWebhookIfEnabled(app: NexusApp, s: Schedule, result: String) {
        val on = app.plugins.isEnabled("webhook")
        val url = app.secure.get(PluginRegistry.KEY_WEBHOOK).orEmpty().trim()
        if (!on || !url.startsWith("http")) return
        val body = JSONObject()
            .put("type", "schedule_result").put("title", s.title).put("prompt", s.prompt)
            .put("result", result.take(2000)).put("at", System.currentTimeMillis()).toString()
        app.appScope.launch(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(url)
                    .post(body.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
                app.http.newCall(req).execute().close()
            }
        }
    }
}

/** 알람이 울리면 예약 작업을 백그라운드에서 실행한다. */
class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? NexusApp ?: return
        val id = intent.getLongExtra(ScheduleAlarm.EXTRA_ID, -1L)
        val s = app.schedules.find(id) ?: return
        if (!s.enabled) return
        val pending = goAsync()
        val ctx = context.applicationContext
        app.appScope.launch {
            try {
                ScheduleAlarm.notify(ctx, (s.id % 100_000).toInt() + 1, "예약 실행 중 · ${s.title}", "NOX가 예약 작업을 실행하고 있어요…")
                val result = app.agent.runSchedule(s)
                val next = app.schedules.recordRun(s.id, result)
                if (next != null) ScheduleAlarm.schedule(ctx, next)
                ScheduleAlarm.notify(ctx, (s.id % 100_000).toInt() + 2, "예약 완료 · ${s.title}", result.take(300))
                ScheduleAlarm.sendWebhookIfEnabled(app, s, result)
            } catch (e: Exception) {
                val next = app.schedules.recordRun(s.id, "실패: ${e.message.orEmpty().take(200)}")
                if (next != null) ScheduleAlarm.schedule(ctx, next)
                ScheduleAlarm.notify(ctx, (s.id % 100_000).toInt() + 2, "예약 실패 · ${s.title}", e.message.orEmpty().take(200))
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}

/** 기기를 재부팅하면 알람이 모두 사라지므로 켜진 예약을 다시 건다. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val app = context.applicationContext as? NexusApp ?: return
        runCatching { ScheduleAlarm.rescheduleAll(context, app.schedules) }
        // 1.0.82 — 재부팅·업데이트 뒤에도 상시 마이크 서비스를 자동 복구한다 (화면 없이도 영구 유지)
        runCatching { AlwaysOnVoiceService.restoreFromBackground(context) }
    }
}
