package com.nexus.agent.agent

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.nexus.agent.NexusApp

/**
 * 1.0.97 — NOX 가 답장하면 카톡 보내듯이 상단 헤드업 알림으로 띄운다.
 *
 *  - 채널 `nox_reply` · 중요도 IMPORTANCE_HIGH → 헤드업 배너 + 소리/진동.
 *  - NotificationCompat.MessagingStyle 로 같은 대화방의 최근 답장 3개까지 한 알림에 쌓아 보여 준다.
 *  - 알림을 누르면 EXTRA_SESSION_ID 로 정확히 그 답장이 온 채팅방을 연다.
 *  - 앱을 앞에서 그 채팅방을 보고 있을 때는 띄우지 않고, 다른 방·백그라운드·화면 꺼짐일 때만 띄운다.
 *  - Role.USER/SYSTEM · 착수 퀵애크(quickAck) · 통화 중 · 알림 권한 없음 · 설정 꺼짐은 조용히 건너뛴다.
 */
object ReplyPolicy {
    const val CHANNEL_ID = "nox_reply"
    const val CHANNEL_NAME = "NOX 답장 알림"
    const val CHANNEL_DESC = "NOX가 답장하면 카톡처럼 상단 배너로 알려 줘요. 누르면 그 채팅방이 열려요."
    const val GROUP_KEY = "nox_replies"
    const val NOTIFICATION_TAG = "nox_reply"
    const val EXTRA_SESSION_ID = "com.nexus.agent.extra.REPLY_SESSION_ID"
    const val MAX_STACK = 3
    const val PREVIEW_MAX = 140
    const val HOME_SCREEN = "HOME"

    /** 알림을 띄워야 하는 답장인가 (순수 정책 — 단위 테스트 대상) */
    fun shouldNotify(
        enabled: Boolean,
        role: Role,
        quickAck: Boolean,
        voiceCallActive: Boolean,
        appInForeground: Boolean,
        viewingHomeSameChat: Boolean,
        sessionId: Long,
        hasPermission: Boolean = true,
    ): Boolean {
        if (!enabled || !hasPermission) return false
        if (role != Role.NEXUS || quickAck) return false
        if (voiceCallActive) return false
        if (sessionId <= 0L) return false
        // 이미 앱 포그라운드에서 그 채팅방을 보고 있으면 카톡처럼 알림을 띄우지 않는다
        if (appInForeground && viewingHomeSameChat) return false
        return true
    }

    /** 같은 방 답장은 같은 알림 ID 로 쌓고, 다른 방은 다른 ID 로 구분한다 (안정적인 해시) */
    fun notificationId(sessionId: Long): Int = (sessionId xor (sessionId ushr 32)).toInt()

    /**
     * 알림 본문 미리보기: TTS/태그/코드블록/마크다운 기호를 걷어 내고 한 줄로 정리한다.
     * 코드만 있는 답장은 `[코드]` 로 표시하고, 너무 길면 PREVIEW_MAX 에서 자른다.
     */
    fun cleanPreview(raw: String, maxChars: Int = PREVIEW_MAX): String {
        if (raw.isBlank()) return ""
        var t = raw
        // 숨은 음성 대본 [tts_script]…[/tts_script]
        t = t.replace(Regex("\\[tts_script[^\\]]*][\\s\\S]*?\\[/tts_script]"), " ")
        // 표정·기분 태그([mood:…] 등)는 기존 stripMoodTags 로 걷어 낸다
        t = Prompt.stripMoodTags(t)
        // 펜스 코드 블록 → [코드]
        t = t.replace(Regex("```[\\s\\S]*?```"), " [코드] ")
        // 이미지·링크 마크다운 → 글자만
        t = t.replace(Regex("!\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        t = t.replace(Regex("\\[([^\\]]+)]\\([^)]*\\)"), "$1")
        // XML/태그(mood·audio·rich 등) 제거
        t = t.replace(Regex("</?[A-Za-z][^>]*>"), " ")
        // 제목·인용·목록 기호
        t = t.replace(Regex("(?m)^\\s{0,3}#{1,6}\\s*"), "")
        t = t.replace(Regex("(?m)^\\s{0,3}>\\s?"), "")
        t = t.replace(Regex("(?m)^\\s{0,3}[-*+]\\s+"), "· ")
        // 굵게·기울임·취소선·인라인 코드 기호
        t = t.replace("**", "").replace("__", "").replace("~~", "").replace("`", "")
        // 표 구분선은 공백으로
        t = t.replace(Regex("\\s*\\|\\s*"), " ")
        t = t.replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return ""
        return if (t.length > maxChars) t.take(maxChars - 1).trimEnd() + "…" else t
    }

    /** 알림 탭 시 그 방을 열도록 MainActivity 에 실어 보내는 세션 id (없으면 -1) */
    fun sessionFromIntent(intent: Intent?): Long = intent?.getLongExtra(EXTRA_SESSION_ID, -1L) ?: -1L
}

/** 같은 대화방의 최근 답장 미리보기 (최대 MAX_STACK 개) — 메모리 전용 */
object ReplyHistory {
    data class Line(val text: String, val at: Long)

    private val bySession = java.util.concurrent.ConcurrentHashMap<Long, ArrayDeque<Line>>()

    fun push(sessionId: Long, line: Line) {
        val q = bySession.computeIfAbsent(sessionId) { ArrayDeque() }
        synchronized(q) {
            q.addLast(line)
            while (q.size > ReplyPolicy.MAX_STACK) q.removeFirst()
        }
    }

    fun snapshot(sessionId: Long): List<Line> {
        val q = bySession[sessionId] ?: return emptyList()
        return synchronized(q) { q.toList() }
    }

    fun clear(sessionId: Long) { bySession.remove(sessionId) }
    fun clearAll() { bySession.clear() }
}

object ReplyNotifier {
    const val EXTRA_SESSION_ID = ReplyPolicy.EXTRA_SESSION_ID
    const val CHANNEL_ID = ReplyPolicy.CHANNEL_ID
    const val GROUP_KEY = ReplyPolicy.GROUP_KEY

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, ReplyPolicy.CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
            description = ReplyPolicy.CHANNEL_DESC
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 120L, 80L, 120L)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
        }
        nm.createNotificationChannel(ch)
    }

    fun hasPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /**
     * NOX 본 답변이 추가됐을 때 호출. 알림을 실제로 띄웠으면 true.
     * @param sessionId 답장이 속한 대화방 id
     * @param rawText 말풍선 원문(마크다운·태그 포함)
     */
    fun notifyReply(
        ctx: Context,
        sessionId: Long,
        rawText: String,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val app = ctx.applicationContext as? NexusApp
        val enabled = runCatching { app?.settings?.replyNotifications ?: true }.getOrDefault(true)
        val fg = NexusApp.isAppInForeground
        val viewingHomeSame = NexusApp.activeScreenName == ReplyPolicy.HOME_SCREEN &&
            NexusApp.viewingHomeSessionId == sessionId
        val callActive = runCatching { app?.voiceCallActive ?: false }.getOrDefault(false)
        if (!ReplyPolicy.shouldNotify(
                enabled = enabled,
                role = Role.NEXUS,
                quickAck = false,
                voiceCallActive = callActive,
                appInForeground = fg,
                viewingHomeSameChat = viewingHomeSame,
                sessionId = sessionId,
                hasPermission = hasPermission(ctx),
            )
        ) return false
        val text = ReplyPolicy.cleanPreview(rawText)
        if (text.isBlank()) return false
        ReplyHistory.push(sessionId, ReplyHistory.Line(text, now))
        return runCatching { post(ctx, sessionId, app?.settings?.agentNameOr() ?: "NOX", now) }.getOrDefault(false)
    }

    private fun post(ctx: Context, sessionId: Long, agentName: String, now: Long): Boolean {
        // 1.0.97 — Android 13+ 는 POST_NOTIFICATIONS 권한이 없으면 notify 가 조용히 무시된다 (lint MissingPermission 도 여기서 확인)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        ensureChannel(ctx)
        val person = Person.Builder().setName(agentName).setImportant(true).build()
        val style = NotificationCompat.MessagingStyle(person)
        ReplyHistory.snapshot(sessionId).forEach { line ->
            style.addMessage(NotificationCompat.MessagingStyle.Message(line.text, line.at, person))
        }
        val tap = Intent(ctx, com.nexus.agent.ui.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_SESSION_ID, sessionId)
        }
        val pi = PendingIntent.getActivity(
            ctx,
            ReplyPolicy.notificationId(sessionId),
            tap,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setStyle(style)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setGroup(GROUP_KEY)
            .setShowWhen(true)
            .setWhen(now)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(false)
            .build()
        NotificationManagerCompat.from(ctx).notify(ReplyPolicy.NOTIFICATION_TAG, ReplyPolicy.notificationId(sessionId), n)
        return true
    }

    /** 그 방을 열었거나 알림을 눌렀을 때 쌓인 알림·미리보기 기록을 정리한다 */
    fun cancel(ctx: Context, sessionId: Long) {
        runCatching {
            NotificationManagerCompat.from(ctx).cancel(ReplyPolicy.NOTIFICATION_TAG, ReplyPolicy.notificationId(sessionId))
        }
        ReplyHistory.clear(sessionId)
    }
}
