package com.nexus.agent.voice

/**
 * 1.0.85 — NOX 채팅 입력창에 타이핑 중일 때 상시 마이크 감시를 잠시 멈추고, 앱 포그라운드에서는
 * 앱 모양 플로팅 버튼을 숨기는 순수 판단 로직 (순수 Kotlin · 단위 테스트 대상).
 *
 *  - 사용자 요청: "채팅 중 상시 마이크 일시 정지 & 플로팅 버튼 방해 방지"
 *  - 타자 소리·주변 소음으로 호출어 감시(AudioRecord·SpeechRecognizer 확인)가 마이크를 켜지 않게 한다.
 *  - 타이핑이 끝나거나 전송하면 [RESUME_DELAY_MS](3초) 뒤 자동으로 복구된다.
 *  - 앱 자체 채팅 화면이 열려 있거나(NOX 앱 포그라운드) 키보드가 올라왔을 때는 앱 모양 플로팅 버튼을 숨겨
 *    타자 치는 손가락에 잘못 눌리지 않게 한다 (NOX 앱 안에는 이미 화면 오른쪽 아래 통화 버튼이 있다).
 */
object ChatTypingPause {
    /** 타이핑·입력창 활성이 끝난 뒤 상시 마이크를 다시 켜기까지 기다리는 시간 (ms) */
    const val RESUME_DELAY_MS = 3_000L

    /** 지금 상시 마이크 감시를 멈춰야 하는가 */
    fun shouldPause(
        typingPaused: Boolean,
        lastTypingAtMs: Long,
        nowMs: Long,
        resumeDelayMs: Long = RESUME_DELAY_MS,
    ): Boolean {
        if (typingPaused) return true
        if (lastTypingAtMs <= 0L) return false
        val elapsed = nowMs - lastTypingAtMs
        return elapsed in 0 until resumeDelayMs
    }

    /** 앱 모양 플로팅 버튼을 숨겨야 하는가 — NOX 앱 포그라운드 또는 입력창/키보드 활성 */
    fun hidesFloatingButton(appInForeground: Boolean, chatInputActive: Boolean = false, imeVisible: Boolean = false): Boolean =
        appInForeground || chatInputActive || imeVisible
}
