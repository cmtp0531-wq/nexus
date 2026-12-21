package com.nexus.agent.agent

/**
 * 1.0.45 — 카톡식 읽음 표시 순수 로직.
 *
 *  - 1:1 일반 채팅: 사용자가 보낸 메시지는 아직 AI 가 읽기 전이면 노란 `1` 을 띄우고,
 *    AI 가 실제로 처리를 시작하면 `unreadCount` 를 0 으로 내리고 `justReadAt` 을 기록해
 *    잠깐 동안 회색 `방금 읽음` 을 보여 준다.
 *  - 자동화 AI 단톡방: 사용자 메시지는 참여 AI 수 N 을 `unreadCount` 로 갖고,
 *    각 AI 역할이 턴을 받아 읽을 때마다 `N → N-1 → … → 0` 으로 하나씩 줄어든다.
 *    (0 이 되면 숫자가 사라지고 `방금 읽음` 이 잠깐 뜬다.)
 *
 * Android 의존성 없는 순수 Kotlin 이라 단위 테스트로 검증한다.
 */
object ReadReceipts {
    /** `방금 읽음` 을 보여 주는 시간 (ms) */
    const val JUST_READ_WINDOW_MS = 8_000L

    const val JUST_READ_LABEL = "방금 읽음"
    const val FAILED_LABEL = "전송 실패"

    /** 1:1 사용자 말풍선 표시: 아직 안 읽었으면 `1`, 방금 읽었으면 `방금 읽음`, 아니면 null */
    fun bubbleLabel(
        unreadCount: Int,
        justReadAt: Long,
        now: Long,
        windowMs: Long = JUST_READ_WINDOW_MS,
        sendFailed: Boolean = false,
    ): String? = when {
        sendFailed -> null
        unreadCount > 0 -> unreadCount.toString()
        justReadAt > 0L && now - justReadAt in 0..windowMs -> JUST_READ_LABEL
        else -> null
    }

    /** 숫자 강조(노랑/앰버)로 그릴지 — 아직 안 읽은 표시일 때 true */
    fun isUnreadLabel(unreadCount: Int, sendFailed: Boolean = false): Boolean = !sendFailed && unreadCount > 0

    /** AI 가 사용자 메시지를 읽기 시작할 때: unread 0 · justReadAt=now */
    fun markRead(item: ChatItem, now: Long): ChatItem =
        if (item.role != Role.USER) item else item.copy(unreadCount = 0, justReadAt = now)

    /** 목록에서 마지막 사용자 메시지 하나를 읽음 처리 */
    fun markLastUserRead(items: List<ChatItem>, now: Long): List<ChatItem> {
        val idx = items.indexOfLast { it.role == Role.USER && !it.sendFailed }
        if (idx < 0) return items
        return items.toMutableList().also { it[idx] = markRead(it[idx], now) }
    }

    /** 사용자 메시지 전송 실패 처리: unread 숨김 + sendFailed */
    fun markSendFailed(item: ChatItem): ChatItem =
        item.copy(unreadCount = 0, justReadAt = 0L, sendFailed = true)

    /** 재전송 성공: 실패 표시를 지우고 다시 unread 1 로 되돌린다 */
    fun markResent(item: ChatItem): ChatItem =
        item.copy(unreadCount = 1, justReadAt = 0L, sendFailed = false)

    // ─────────── 자동화 AI 단톡방 ───────────

    /** 단톡방에서 사용자가 보낸 메시지의 초기 미읽음 수 = 참여 AI 수 N */
    fun groupUnreadOnSend(aiCount: Int): Int = aiCount.coerceAtLeast(0)

    /** AI 한 명이 읽을 때마다 1 감소 (0 아래로 내려가지 않는다) */
    fun afterAiRead(unread: Int): Int = (unread - 1).coerceAtLeast(0)

    /** 단톡방 사용자 말풍선 표시: `4` → `3` → … → `방금 읽음` */
    fun groupBubbleLabel(
        unreadCount: Int,
        justReadAt: Long,
        now: Long,
        windowMs: Long = JUST_READ_WINDOW_MS,
    ): String? = when {
        unreadCount > 0 -> unreadCount.toString()
        justReadAt > 0L && now - justReadAt in 0..windowMs -> JUST_READ_LABEL
        else -> null
    }
}
