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

/** 1.0.37 — 알림 감시가 수집한 알림 한 건. 1.0.46 — key·dismissed·briefed 추가(놓친 알림만 브리핑) */
data class NoxNotice(
    val pkg: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val important: Boolean,
    /** 상태바 알림 고유 key (StatusBarNotification.key) — 사용자가 지우면 제거로 표시한다 */
    val key: String = "",
    /** 사용자가 탭해서 지웠거나 상태바에서 사라진 알림인지 */
    val dismissed: Boolean = false,
    /** 이미 놓친 알림 브리핑에 한 번 쓰였는지 */
    val briefed: Boolean = false,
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
    /** 1.0.46 — 놓친 알림 브리핑 기준: 이 시간(15분) 넘게 지우지 않고 남아 있는 중요 알림만 짚어 준다 */
    const val BRIEFING_DELAY_MS = 15 * 60_000L
    /** 1.0.48 — 한 번의 브리핑에 자세히 보여 줄 최근 알림 최대 건수 (여러 건이면 말풍선 1개에 묶음 요약) */
    const val BRIEFING_MAX_ITEMS = 2

    /** 1.0.46 — 알림 브리핑에서 제외할 시스템·광고성 패키지 */
    val SYSTEM_PACKAGES: Set<String> = setOf(
        "android", "com.android.systemui", "com.android.settings", "com.android.providers.downloads",
        "com.google.android.gms", "com.google.android.gms.persistent", "com.google.android.apps.wellbeing",
        "com.samsung.android.app.update", "com.samsung.android.settings", "com.sec.android.app.samsungapps",
        "com.google.android.packageinstaller", "com.samsung.android.mobileservice",
    )

    /** 1.0.46 — 광고·이벤트·마케팅 알림을 걸러 내는 키워드 */
    val AD_KEYWORDS: List<String> = listOf(
        "광고", "할인", "쿠폰", "이벤트", "프로모션", "특가", "세일", "추천 상품", "신상품", "포인트 적립",
        "리워드", "무료 체험", "구독 추천", "업데이트 안내", "앱 업데이트", "설치해", "지금 설치", "만나 보세요",
        "놓치지 마세요", "마감 임박", "한정 판매", "최저가",
    )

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

    /** 1.0.46 — 시스템·광고·마케팅 알림인지 (브리핑에서 제외) */
    fun isAdOrSystem(pkg: String, title: String, text: String, systemPkgs: Set<String> = SYSTEM_PACKAGES): Boolean {
        if (pkg in systemPkgs) return true
        val all = (title + " " + text).lowercase()
        return AD_KEYWORDS.any { all.contains(it.lowercase()) }
    }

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
        if (isAdOrSystem(pkg, title, text)) return false
        if (pkg in IMPORTANT_PACKAGES) return true
        val all = (title + " " + text).lowercase()
        return IMPORTANT_KEYWORDS.any { all.contains(it.lowercase()) }
    }

    /** 링버퍼에 한 건 추가 — 최대 [max] 건만 남긴다 (오래된 것부터 제거) */
    fun push(list: List<NoxNotice>, n: NoxNotice, max: Int = MAX_BUFFER): List<NoxNotice> {
        val out = (list + n)
        return if (out.size > max) out.takeLast(max) else out
    }

    /** 1.0.46 — 같은 key 알림이 다시 올라오면(내용 갱신) 새 항목을 덧붙이지 않고 교체한다 */
    fun upsert(list: List<NoxNotice>, n: NoxNotice, max: Int = MAX_BUFFER): List<NoxNotice> {
        val base = if (n.key.isNotBlank()) list.filterNot { it.key == n.key } else list
        return push(base, n, max)
    }

    /** 1.0.46 — 사용자가 탭해 지운(상태바에서 사라진) 알림을 dismissed 로 표시 */
    fun markDismissed(list: List<NoxNotice>, key: String): List<NoxNotice> {
        if (key.isBlank()) return list
        return list.map { if (it.key == key) it.copy(dismissed = true) else it }
    }

    /**
     * 1.0.46 — 지금 브리핑할 "놓친" 중요 알림만 골라낸다.
     * 중요 + 사용자가 지우지 않음 + 아직 브리핑 안 함 + 올라온 지 [delayMs](15분) 이상 지남.
     */
    fun dueForBriefing(
        list: List<NoxNotice>,
        now: Long,
        delayMs: Long = BRIEFING_DELAY_MS,
        limit: Int = 5,
    ): List<NoxNotice> = list.asReversed()
        .filter { it.important && !it.dismissed && !it.briefed && now - it.postedAt >= delayMs }
        .take(limit.coerceIn(1, 20))

    /** 1.0.46 — 브리핑에 쓴 알림을 briefed 로 표시해 다시 반복하지 않는다 */
    fun markBriefed(list: List<NoxNotice>, targets: List<NoxNotice>): List<NoxNotice> {
        if (targets.isEmpty()) return list
        val keys = targets.mapNotNull { t -> t.key.takeIf { it.isNotBlank() } }.toSet()
        val stamps = targets.map { it.pkg to it.postedAt }.toSet()
        return list.map { n ->
            if (!n.briefed && ((n.key.isNotBlank() && n.key in keys) || (n.pkg to n.postedAt) in stamps)) n.copy(briefed = true) else n
        }
    }

    /** 1.0.46 — 놓친 알림 브리핑용 요약문 (브리핑 시점에만 생성) */
    fun missedDigest(list: List<NoxNotice>, limit: Int = 5): String {
        if (list.isEmpty()) return "놓친 중요 알림이 없어요."
        val fmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREAN)
        return list.joinToString("\n") { n ->
            val t = n.text.take(120)
            "🔔 [${n.appLabel}] ${n.title.ifBlank { "(제목 없음)" }}" + (if (t.isNotBlank()) " — $t" else "") + " (${fmt.format(java.util.Date(n.postedAt))})"
        }
    }

    /** 1.0.48 — 브리핑 한 건을 한 줄로: `[앱] 제목 — 본문` */
    fun briefingLine(n: NoxNotice): String {
        val t = n.text.take(120)
        return "[${n.appLabel}] ${n.title.ifBlank { "(제목 없음)" }}" + (if (t.isNotBlank()) " — $t" else "")
    }

    /**
     * 1.0.48 — 놓친 알림 여러 건이 한꺼번에 올라와도 말풍선을 도배하지 않도록 **하나의 묶음 브리핑 본문**을 만든다.
     *  - 자세한 내용은 최신 [maxItems](최대 2)건까지만, 나머지는 `외 N건` 한 줄로 요약한다.
     *  - 1건이면 그냥 한 줄, 여러 건이면 줄바꿈으로 묶어 1개 말풍선에 담는다.
     */
    fun briefingBody(list: List<NoxNotice>, maxItems: Int = BRIEFING_MAX_ITEMS): String {
        if (list.isEmpty()) return ""
        val items = list.take(maxItems.coerceIn(1, BRIEFING_MAX_ITEMS))
        if (list.size == 1) return briefingLine(items[0])
        val extra = list.size - items.size
        val sb = StringBuilder()
        items.forEachIndexed { i, n ->
            if (i > 0) sb.append('\n')
            sb.append("· ").append(briefingLine(n))
        }
        if (extra > 0) sb.append("\n· 외 ").append(extra).append("건")
        return sb.toString()
    }

    /** 1.0.48 — 여러 건 묶음 브리핑인지 (말풍선 제목에 건수를 붙일지 판단) */
    fun isBriefingBundle(list: List<NoxNotice>): Boolean = list.size > 1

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
 *  - 1.0.46 — 새 알림이 오자마자 실시간으로 채팅에 말하지 않는다. 사용자가 15분 넘게 지우지 않고
 *    남겨 둔(놓친) 중요 알림만 [flushDue] 가 [important] SharedFlow 로 흘려 브리핑한다.
 *    에이전트의 `read_notifications` 도구로 "놓친 알림 있어?" 에 바로 답할 수 있다.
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
        // 1.0.46 — 진행 중 알림·그룹 요약·시스템·광고 알림은 기록하지 않는다
        if (ongoing) return
        if (summary) return
        if (NoticeRules.isAdOrSystem(pkg, title, text)) return
        val important = NoticeRules.isImportant(pkg, title, text, ongoing, summary, packageName)
        val notice = NoxNotice(
            pkg = pkg,
            appLabel = NoticeRules.appLabelOf(pkg),
            title = title.take(120),
            text = text.take(240),
            postedAt = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
            important = important,
            key = sbn.key.orEmpty(),
        )
        // 1.0.46 — 도착 즉시 채팅 브리핑을 띄우지 않고 링버퍼에만 기록한다 (15분 뒤에도 안 지웠으면 브리핑)
        record(notice)
    }

    /** 1.0.46 — 사용자가 알림을 탭해 지우거나 상태바에서 사라지면 놓친 알림 후보에서 제외한다 */
    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val k = sbn?.key.orEmpty()
        if (k.isNotBlank()) dismiss(k)
    }

    companion object {
        const val MAX_BUFFER = NoticeRules.MAX_BUFFER

        val connected = MutableStateFlow(false)

        private val lock = Any()
        private val _recent = MutableStateFlow<List<NoxNotice>>(emptyList())
        val recent: StateFlow<List<NoxNotice>> = _recent

        private val _important = MutableSharedFlow<NoxNotice>(extraBufferCapacity = 16)
        val importantFlow: SharedFlow<NoxNotice> = _important
        /** 1.0.48 — 여러 건이 한꺼번에 올라왔을 때 말풍선 도배 없이 **1개의 묶음 브리핑**으로 보내는 흐름 */
        private val _briefings = MutableSharedFlow<List<NoxNotice>>(extraBufferCapacity = 4)
        val briefingFlow: SharedFlow<List<NoxNotice>> = _briefings

        /** 어느 기기/서비스에서든 링버퍼에 기록 (테스트에서도 사용) */
        fun record(n: NoxNotice): List<NoxNotice> = synchronized(lock) {
            val next = if (n.key.isBlank()) NoticeRules.push(_recent.value, n, MAX_BUFFER)
            else NoticeRules.upsert(_recent.value, n, MAX_BUFFER)
            _recent.value = next
            next
        }

        /** 1.0.46 — 사용자가 지운 알림을 dismissed 로 표시 */
        fun dismiss(key: String): List<NoxNotice> = synchronized(lock) {
            val next = NoticeRules.markDismissed(_recent.value, key)
            _recent.value = next
            next
        }

        /**
         * 1.0.46 — 15분 넘게 지우지 않고 남은 놓친 중요 알림을 꺼내 briefed 로 표시하고
         * importantFlow 로 흘려 보낸다 (NexusApp 이 주기적으로 호출).
         * 1.0.48 — 개별 알림을 5개씩 연속 발행해 채팅을 도배하지 않고, 한 번에 **묶음 1개**(briefingFlow)로만 흘려 보낸다.
         */
        fun flushDue(now: Long = System.currentTimeMillis()): List<NoxNotice> = synchronized(lock) {
            val due = NoticeRules.dueForBriefing(_recent.value, now)
            if (due.isEmpty()) return emptyList()
            _recent.value = NoticeRules.markBriefed(_recent.value, due)
            _briefings.tryEmit(due)
            due
        }

        /** 1.0.46 — "놓친 알림 있어?" 에 바로 답할 때 쓰는 놓친 중요 알림 요약 */
        fun missedDigest(limit: Int = 5, now: Long = System.currentTimeMillis()): String =
            NoticeRules.missedDigest(NoticeRules.dueForBriefing(_recent.value, now).ifEmpty {
                _recent.value.asReversed().filter { it.important && !it.dismissed }.take(limit.coerceIn(1, 20))
            }, limit)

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
