package com.nexus.agent.voice

/**
 * 1.0.67 — 상시 마이크 대기용 PCM 원형 버퍼 (순수 Kotlin · 단위 테스트 대상).
 *
 *  - [capacity] 개의 16-bit PCM 샘플을 원형으로 계속 보관한다 (16kHz · 1.8초 = 28800 샘플).
 *  - [write] 로 들어오는 폴링 조각(200ms)을 끊김 없이 이어 붙이고, [snapshotLast] 로 최근 n 샘플을
 *    시간순(오래된 → 최신)으로 꺼낸다. 큰 소리가 난 순간 버퍼에 남아 있던 "직전 0.5초" 와
 *    이후 읽어 들인 "직후 1.0초" 를 잘림 없이 합쳐 호출어 템플릿·화자 비교에 쓴다.
 */
class RingBuffer(val capacity: Int) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val buf = ShortArray(capacity)

    /** 다음에 쓸 위치 */
    private var writePos = 0

    /** 지금까지 버퍼에 남아 있는 유효 샘플 수 (0..capacity) */
    var size: Int = 0
        private set

    fun clear() {
        writePos = 0
        size = 0
    }

    /** [src] 의 [offset] 부터 [length] 개 샘플을 버퍼 끝에 이어 쓴다 (가득 차면 가장 오래된 것부터 덮어쓴다) */
    fun write(src: ShortArray, offset: Int = 0, length: Int = src.size - offset) {
        val len = length.coerceAtMost(src.size - offset)
        if (len <= 0) return
        // capacity 보다 긴 조각은 마지막 capacity 개만 남긴다
        val start = if (len > capacity) offset + (len - capacity) else offset
        val count = minOf(len, capacity)
        for (k in 0 until count) {
            buf[writePos] = src[start + k]
            writePos = (writePos + 1) % capacity
        }
        size = minOf(capacity, size + count)
    }

    /** 최근 [n] 샘플을 시간순으로 돌려준다. 버퍼에 있는 것보다 많으면 있는 만큼만. */
    fun snapshotLast(n: Int): ShortArray {
        val take = n.coerceIn(0, size)
        if (take == 0) return ShortArray(0)
        val out = ShortArray(take)
        var start = writePos - take
        if (start < 0) start += capacity
        var idx = start
        for (i in 0 until take) {
            out[i] = buf[idx]
            idx++
            if (idx == capacity) idx = 0
        }
        return out
    }

    /** 버퍼 전체(있는 만큼)를 시간순으로 */
    fun snapshotAll(): ShortArray = snapshotLast(size)

    /** 최근 [n] 샘플의 음압 dB (없으면 0) */
    fun dbOfLast(n: Int): Double {
        val s = snapshotLast(n)
        return WakeGate.dbOf(s)
    }
}
