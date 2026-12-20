package com.nexus.agent.device

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** 1.0.37 — 알림 감시가 수집한 알림 한 건 */
data class NoxNotice(
    val pkg: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val important: Boolean,
)

/**
 * 1.0.37 — 알림 필터·링버퍼 순수 규칙 (단위 테스트 대상).
 *  - 카톡·Gmail·클래스룸·GitHub 등 주요 앱 + 메일·일정·메시지·마감 같은 중요 키워드를 중요 알림으로 본다.
 *  - 진행 중(ongoing)·그룹 요약·우리 앱 알림은 버리거나 중요에서 제외한다.
 *  - 메모리 링버퍼는 최대 [MAX_BUFFER](50)건만 유지한다.
 */
object NoticeRules {
    const val MAX_BUFFER = 50
    const val SELF_PACKAGE = "com.nexus.agent"

    val IMPORTANT_PACKAGES: Set<String> = setOf(
        "com.kakao.talk", "com.google.android.gm", "com.google.android.apps.classroom",
        "com.github.android", "com.google.android.calendar", "com.Slack", "com.discord",
        "com.nhn.android.mail", "com.microsoft.office.outlook", "com.android.mms",
        "com.samsung.android.messaging", "com.google.android.apps.messaging",
    )

    val IMPORTANT_KEYWORDS: List<String> = listOf(
        "메일", "일정", "초대", "회의", "과제", "마감", "제출", "pull request", "댓글", "멘션",
        "메시지", "문자", "카톡", "문의", "결제", "배송", "리뷰", "issue", "PR ", "새 메일", "답장",
    )

    val APP_LABELS: Map<String, String> = mapOf(
        "com.kakao.talk" to "카카오톡",
        "com.google.android.gm" to "Gmail",
        "com.google.android.apps.classroom" to "클래스룸",
        "com.github.android" to "GitHub",
        "com.google.android.calendar" to "캘린더",
        "com.Slack" to "Slack",
        "com.discord" to "Discord",
        "com.nhn.android.mail" to "네이버 메일",
        "com.microsoft.office.outlook" to "Outlook",
        "com.android.mms" to "문자",
        "com.samsung.android.messaging" to "메시지",
        "com.google.android.apps.messaging" to "메시지",
    )

    fun appLabelOf(pkg: String): String =
        APP_LABELS[pkg] ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }.ifBlank { pkg }

    fun isImportant(
        pkg: String,
        title: String,
        text: String,
        ongoing: Boolean = false,
        groupSummary: Boolean = false,
        selfPkg: String = SELF_PACKAGE,
    ): Boolean {
        if (pkg == selfPkg) return false
        if (groupSummary) return false
        if (ongoing) return false
        if (pkg in IMPORTANT_PACKAGES) return true
        val all = (title + " " + text).lowercase()
        return IMPORTANT_KEYWORDS.any { all.contains(it.lowercase()) }
    }

    /** 링버퍼에 한 건 추가 — 최대 [max] 건만 남긴다 (오래된 것부터 제거) */
    fun push(list: List<NoxNotice>, n: NoxNotice, max: Int = MAX_BUFFER): List<NoxNotice> {
        val out = (list + n)
        return if (out.size > max) out.takeLast(max) else out
    }

    /** AI·설정 화면에 보여 줄 알림 요약문 */
    fun digest(list: List<NoxNotice>, importantOnly: Boolean = true, limit: Int = 12): String {
        val picked = list.asReversed().filter { !importantOnly || it.important }.take(limit.coerceIn(1, 50))
        if (picked.isEmpty()) return if (importantOnly) "최근 중요한 알림이 없어요." else "최근 알림이 없어요."
        val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREAN)
        return picked.joinToString("\n") { n ->
            val head = if (n.important) "🔔" else "•"
            val t = n.text.take(120)
            "$head [${n.appLabel}] ${n.title.ifBlank { "(제목 없음)" }}" + (if (t.isNotBlank()) " — $t" else "") + " (${fmt.format(java.util.Date(n.postedAt))})"
        }
    }
}

/**
 * 1.0.37 — 안드로이드 알림 감시 서비스(NotificationListenerService).
 *
 *  - 사용자가 설정 → 알림 접근 권한(알림 감시)을 켜면 카톡·Gmail·클래스룸·GitHub 등 주요 알림을 수신한다.
 *  - 메모리 안 링버퍼(최대 50건)에만 보관하고 별도 저장·전송은 하지 않는다.
 *  - 중요 알림은 [important] SharedFlow 로 흘려 앱 내 브리핑/채팅에 띄우고,
 *    에이전트의 `read_notifications` 도구로 "방금 온 알림 확인해 줘" 에 바로 답할 수 있다.
 */
class NoxNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        connected.value = true
        super.onListenerConnected()
    }

    override fun onListenerDisconnected() {
        connected.value = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        val n = sbn.notification ?: return
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val text = (if (big.isNotBlank()) big else extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()).trim()
        if (title.isEmpty() && text.isEmpty()) return
        val flags = n.flags
        val ongoing = flags and Notification.FLAG_ONGOING_EVENT != 0
        val summary = flags and Notification.FLAG_GROUP_SUMMARY != 0
        val important = NoticeRules.isImportant(pkg, title, text, ongoing, summary, packageName)
        if (ongoing && !important) return
        if (summary) return
        val notice = NoxNotice(
            pkg = pkg,
            appLabel = NoticeRules.appLabelOf(pkg),
            title = title.take(120),
            text = text.take(240),
            postedAt = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
            important = important,
        )
        record(notice)
        if (important) _important.tryEmit(notice)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) = Unit

    companion object {
        const val MAX_BUFFER = NoticeRules.MAX_BUFFER

        val connected = MutableStateFlow(false)

        private val lock = Any()
        private val _recent = MutableStateFlow<List<NoxNotice>>(emptyList())
        val recent: StateFlow<List<NoxNotice>> = _recent

        private val _important = MutableSharedFlow<NoxNotice>(extraBufferCapacity = 8)
        val importantFlow: SharedFlow<NoxNotice> = _important

        /** 어느 기기/서비스에서든 링버퍼에 기록 (테스트에서도 사용) */
        fun record(n: NoxNotice): List<NoxNotice> = synchronized(lock) {
            val next = NoticeRules.push(_recent.value, n, MAX_BUFFER)
            _recent.value = next
            next
        }

        fun clear() { synchronized(lock) { _recent.value = emptyList() } }

        fun digest(importantOnly: Boolean = true, limit: Int = 12): String =
            NoticeRules.digest(_recent.value, importantOnly, limit)

        /** 설정 → 알림 접근 권한이 이 앱에 켜져 있는지 확인 */
        fun isPermissionEnabled(context: Context): Boolean {
            val flat = runCatching {
                Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            }.getOrNull().orEmpty()
            if (flat.isBlank()) return false
            val component = ComponentName(context.packageName, NoxNotificationListener::class.java.name)
            return flat.split(':').any { entry ->
                val e = entry.trim()
                e.equals(component.flattenToString(), ignoreCase = true) ||
                    (e.startsWith(context.packageName) && e.contains(NoxNotificationListener::class.java.name))
            }
        }

        /** 알림 접근 권한 설정 화면 열기 */
        fun openSettings(context: Context) {
            runCatching {
                context.startActivity(
                    Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}
