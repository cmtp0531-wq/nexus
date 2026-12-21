package com.nexus.agent.data

import java.util.concurrent.atomic.AtomicLong

/**
 * 1.0.46 — 앱 어디서 만들어도 절대 겹치지 않는 단조 증가 ID 발급기.
 *
 * `System.currentTimeMillis()` 두 번이 같은 1ms 안에 떨어지면 같은 값이 나와
 * Compose `LazyColumn` 의 `key` 가 중복되며 `IllegalArgumentException: Key was already used` 로
 * 앱이 즉사하던 문제를 원천 차단한다. 지금 시각보다 항상 이전에 발급한 값 + 1 이상을
 * CAS(compareAndSet) 로 원자적으로 발급하므로 스레드가 여러 개여도 겹치지 않는다.
 */
object UniqueIds {
    private val seq = AtomicLong(0L)

    /** 지금 시각(ms) 기준으로, 이전에 발급한 값보다 항상 1 이상 큰 값을 원자적으로 발급한다. */
    fun next(now: Long = System.currentTimeMillis()): Long {
        while (true) {
            val last = seq.get()
            val candidate = if (now > last) now else last + 1L
            if (seq.compareAndSet(last, candidate)) return candidate
        }
    }

    /** 불러온 기존 최대 ID 보다 다음 발급 값이 반드시 커지도록 보정한다. */
    fun ensureAbove(maxSeen: Long) {
        if (maxSeen <= 0L) return
        while (true) {
            val last = seq.get()
            if (last >= maxSeen) return
            if (seq.compareAndSet(last, maxSeen)) return
        }
    }
}
