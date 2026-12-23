package com.nexus.agent.agent

/**
 * 1.0.61 — 이미지·동영상 대화방(ImageChatStore · VideoChatStore) 전환 정책 (순수 로직 · 단위 테스트 대상).
 *
 * 사용자 제보: "이미지랑 동영상 채팅 나갔다 들어오면 생성 중지하는데;;"
 *  - 같은 방으로 돌아왔을 때(`openId == currentId`) 진행 중인 생성 job 을 절대 취소하지 않는다.
 *  - 다른 방으로 열어도 이전 방의 job 을 죽이지 않고 백그라운드에서 끝까지 진행시켜 그 방의 저장 기록에 붙인다.
 *  - 결과가 도착했을 때 화면에 보이는 방이 그 방일 때만 `_messages`/`_running`/`_status` 를 갱신한다.
 */
object MediaChatPolicy {
    /** 1.0.61 — [openId] 방을 열 때 진행 중인 job 을 취소해야 하는가. 같은 방이든 다른 방이든 절대 취소하지 않는다. */
    fun shouldCancelJobOnOpen(openId: Long, currentId: Long?): Boolean = false

    /** 사이드바에서 지금 보고 있는 같은 방으로 다시 들어왔는가 (이 경우 상태를 건드리지 않고 활성 표시만 갱신). */
    fun isSameSession(openId: Long, currentId: Long?): Boolean = currentId != null && openId == currentId

    /** 백그라운드에서 끝난 [runSessionId] 결과를 지금 보고 있는 방([viewingId])의 화면 상태에 반영해야 하는가. */
    fun shouldUpdateVisibleState(runSessionId: Long, viewingId: Long?): Boolean = viewingId != null && runSessionId == viewingId
}
