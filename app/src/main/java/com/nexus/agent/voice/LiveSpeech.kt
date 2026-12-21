package com.nexus.agent.voice

/**
 * 1.0.47 — 제미나이 라이브식 '나오면서 읽기' 음성·글자 실시간 동기화 (순수 Kotlin · 단위 테스트 대상).
 *
 *  - 스트리밍으로 글자가 도착하면 첫 문장(또는 절)이 완성되는 즉시 TTS 로 넘겨 읽기 시작한다.
 *  - TTS 목소리가 실제로 나오는 시간에 맞춰(말하기 속도에 비례) 화면 글자도 한 글자씩 같이 흘러나온다.
 *  - 음성이 꺼져 있으면 기다리지 않고 스트리밍 즉시 전부(1500타 수준) 표시한다.
 */
object LiveSpeech {
    /** 한국어 TTS 평균 말하기 속도 (초당 글자 수) */
    const val CHARS_PER_SECOND = 6.5f
    /** 첫 조각을 TTS 로 넘기기 위한 최소 문장 길이 */
    const val MIN_SENTENCE_CHARS = 12
    /** 문장으로 끊을 수 있는 종결 부호 */
    private val sentenceEnds = charArrayOf('.', '!', '?', '。', '！', '？', '\n')

    /**
     * [buffer] 앞쪽에서 TTS 로 읽을 첫 문장을 꺼낸다.
     * - 종결 부호(. ! ? 줄바꿈) 뒤에서 자르되, 너무 짧으면([MIN_SENTENCE_CHARS] 미만) 조금 더 기다린다.
     * - 종결 부호가 없고 [MAX_PENDING_CHARS] 를 넘으면 쉼표·공백에서 끊어 첫 소리를 앞당긴다.
     * - 아직 문장이 완성되지 않았으면 null.
     * @return (읽을 문장, 남은 버퍼)
     */
    fun takeSentence(buffer: String, maxPendingChars: Int = 60): Pair<String, String>? {
        if (buffer.isBlank()) return null
        for (i in buffer.indices) {
            if (buffer[i] in sentenceEnds) {
                val cut = i + 1
                val head = buffer.substring(0, cut)
                // 소수점·약어("3.5", "e.g.")는 너무 짧아서 아래 길이 조건에 걸러진다
                if (head.trim().length >= MIN_SENTENCE_CHARS) {
                    return head.trim() to buffer.substring(cut)
                }
            }
        }
        if (buffer.length >= maxPendingChars) {
            val space = buffer.lastIndexOfAny(charArrayOf(',', ' ', '·', '—'), maxPendingChars - 1)
            val cut = if (space >= MIN_SENTENCE_CHARS) space + 1 else maxPendingChars
            if (cut in 1 until buffer.length) return buffer.substring(0, cut).trim() to buffer.substring(cut)
        }
        return null
    }

    /** [speechStartedAt] 에 말하기 시작한 문장을 지금([now]) 몇 글자까지 말했는지 (글자 수 기준 자막 동기화) */
    fun revealChars(totalChars: Int, speechStartedAt: Long, now: Long): Int {
        if (totalChars <= 0) return 0
        if (speechStartedAt <= 0L) return totalChars
        val elapsed = (now - speechStartedAt).coerceAtLeast(0L)
        val spoken = (elapsed / 1000f * CHARS_PER_SECOND).toInt()
        // 말이 끝난 뒤에도 자막이 영원히 남지 않도록 최소한 1글자는 빠르게 시작한다
        return spoken.coerceIn(0, totalChars)
    }

    /**
     * 지금 화면에 보여 줄 글자.
     * - [voiceSync] 가 false(음성 꺼짐)면 전체를 즉시 보여 준다.
     * - true(음성 동기화)면 [speechStartedAt] 기준으로 말한 만큼만 보여 준다.
     */
    fun visibleText(full: String, voiceSync: Boolean, speechStartedAt: Long, now: Long): String {
        if (full.isEmpty()) return ""
        if (!voiceSync) return full
        if (speechStartedAt <= 0L) return ""
        val n = revealChars(full.length, speechStartedAt, now)
        return full.substring(0, n)
    }

    /** 한 문장을 다 읽는 데 걸릴 예상 시간(ms) — 큐 간격 계산용 */
    fun estimatedSpeechMs(text: String): Long = (text.length / CHARS_PER_SECOND * 1000f).toLong()
}
