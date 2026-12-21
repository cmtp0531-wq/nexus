package com.nexus.agent.voice

/**
 * 1.0.47 — 제미나이 라이브식 '나오면서 읽기' 음성·글자 실시간 동기화 (순수 Kotlin · 단위 테스트 대상).
 *
 *  - 스트리밍으로 글자가 도착하면 첫 문장(또는 절)이 완성되는 즉시 TTS 로 넘겨 읽기 시작한다.
 *  - TTS 목소리가 실제로 나오는 시간에 맞춰(말하기 속도에 비례) 화면 글자도 한 글자씩 같이 흘러나온다.
 *  - 음성이 꺼져 있으면 기다리지 않고 스트리밍 즉시 전부(1500타 수준) 표시한다.
 *
 * 1.0.48 — 문장마다 TTS API를 직렬 호출해 끊기던 문제 수정:
 *  - 첫 청크만 빠르게(30~50자) 선출발하고, 이후 문장들은 250~350자 큰 덩어리로 묶어 내보낸다.
 */
object LiveSpeech {
    /** 한국어 TTS 평균 말하기 속도 (초당 글자 수) */
    const val CHARS_PER_SECOND = 6.5f
    /** 첫 조각을 TTS 로 넘기기 위한 최소 문장 길이 */
    const val MIN_SENTENCE_CHARS = 12
    /** 1.0.48 — 첫 문장 선출발 최대 글자 수 (30~50자 안팎에서 첫 소리를 최대한 빨리 터뜨린다) */
    const val FIRST_CHUNK_MAX_CHARS = 50
    /** 1.0.48 — 첫 문장 이후 묶음 청크의 최소·최대 글자 수 (문장마다 따로 부르지 않고 큰 덩어리로) */
    const val BULK_MIN_CHARS = 250
    const val BULK_MAX_CHARS = 350
    /** 문장으로 끊을 수 있는 종결 부호 */
    private val sentenceEnds = charArrayOf('.', '!', '?', '。', '！', '？', '\n')

    /**
     * [buffer] 앞쪽에서 TTS 로 읽을 첫 문장을 꺼낸다.
     * - 종결 부호(. ! ? 줄바꿈) 뒤에서 자르되, 너무 짧으면([MIN_SENTENCE_CHARS] 미만) 조금 더 기다린다.
     * - 종결 부호가 없고 [maxPendingChars] 를 넘으면 쉼표·공백에서 끊어 첫 소리를 앞당긴다.
     * - 아직 문장이 완성되지 않았으면 null.
     * 1.0.48 — 기본 상한을 50자([FIRST_CHUNK_MAX_CHARS])로 줄여 첫 문장을 빠르게 선출발한다.
     * @return (읽을 문장, 남은 버퍼)
     */
    fun takeSentence(buffer: String, maxPendingChars: Int = FIRST_CHUNK_MAX_CHARS): Pair<String, String>? {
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

    /**
     * 1.0.48 — 첫 문장 이후의 다음 "큰 덩어리"를 꺼낸다.
     *  - 버퍼가 [minChars] 미만이면 null → 12~60자마다 따로 TTS 를 부르지 않고 묶어 기다린다.
     *  - [minChars] 이상이면 [maxChars] 이하 구간의 마지막 문장 끝에서 잘라 한 번의 TTS 요청으로
     *    250~350자 안팎을 읽게 한다. 아직 [maxChars] 에 못 미쳤고 문장 끝도 없으면 더 쌓아 기다린다.
     *  - [maxChars] 를 넘겼으면 공백(없으면 [maxChars])에서 안전하게 자른다.
     *  - 스트리밍이 끝났을 때 남은 내용은 호출 쪽이 그대로 마지막 청크로 넘긴다.
     */
    fun takeBulkChunk(
        buffer: String,
        minChars: Int = BULK_MIN_CHARS,
        maxChars: Int = BULK_MAX_CHARS,
    ): Pair<String, String>? {
        if (buffer.length < minChars) return null
        val limit = minOf(maxChars, buffer.length)
        var cut = -1
        for (i in (minChars - 1).coerceAtLeast(0) until limit) {
            if (buffer[i] in sentenceEnds) cut = i + 1
        }
        if (cut < minChars) {
            if (buffer.length < maxChars) return null
            val space = buffer.lastIndexOf(' ', limit - 1)
            cut = if (space >= minChars) space + 1 else limit
        }
        val head = buffer.substring(0, cut).trim()
        if (head.isEmpty()) return null
        return head to buffer.substring(cut)
    }

    /** [speechStartedAt] 에 말하기 시작한 문장을 지금([now]) 몇 글자까지 말했는지 (글자 수 기준 자막 동기화) */
    fun revealChars(totalChars: Int, speechStartedAt: Long, now: Long): Int =
        revealChars(totalChars, speechStartedAt, now, 1f)

    /**
     * 1.0.48 — 실제 말하기 속도 (초당 글자 수): `CHARS_PER_SECOND × speechRate` (TTS 배속 반영).
     * 말풍선 타이핑이 말하는 속도와 똑같이 맞물리게 하는 기준값이다.
     */
    fun charsPerSecond(speechRate: Float = 1f): Float = CHARS_PER_SECOND * speechRate.coerceIn(0.5f, 2f)

    /** 1.0.48 — TTS 배속([speechRate])을 반영해 지금까지 말한 글자 수를 계산한다 */
    fun revealChars(totalChars: Int, speechStartedAt: Long, now: Long, speechRate: Float): Int {
        if (totalChars <= 0) return 0
        if (speechStartedAt <= 0L) return totalChars
        val elapsed = (now - speechStartedAt).coerceAtLeast(0L)
        val spoken = (elapsed / 1000f * charsPerSecond(speechRate)).toInt()
        // 말이 끝난 뒤에도 자막이 영원히 남지 않도록 최소한 1글자는 빠르게 시작한다
        return spoken.coerceIn(0, totalChars)
    }

    /**
     * 지금 화면에 보여 줄 글자.
     * - [voiceSync] 가 false(음성 꺼짐)면 전체를 즉시 보여 준다.
     * - true(음성 동기화)면 [speechStartedAt] 기준으로 말한 만큼만 보여 준다.
     * 1.0.48 — [speechRate] 배속을 반영해 말하는 속도 그대로 한 글자씩 흐르게 한다.
     */
    fun visibleText(full: String, voiceSync: Boolean, speechStartedAt: Long, now: Long, speechRate: Float = 1f): String {
        if (full.isEmpty()) return ""
        if (!voiceSync) return full
        if (speechStartedAt <= 0L) return ""
        val n = revealChars(full.length, speechStartedAt, now, speechRate)
        return full.substring(0, n)
    }

    /**
     * 1.0.49 — 실제 재생 위치 기반 '지금까지 말한 글자 수'([spokenChars])를 화면 본문([displayText])의
     * 글자 수 기준으로 비율 매핑한다 (순수 Kotlin · 단위 테스트 대상).
     *
     * TTS 는 마크다운 기호·코드·리치 태그를 정리한 [totalSpeechChars] 글자를 읽지만 화면 말풍선은
     * [displayText] 를 보여 주므로 두 길이가 약간 다를 수 있다. 재생된 오디오 비율만큼 화면 글자도
     * 정확히 같은 비율로 드러나게 해 소리와 타이핑이 1:1 로 맞물린다.
     *  - 아직 소리가 시작되지 않았으면(spokenChars <= 0) 0글자
     *  - 발화가 끝까지 진행됐으면(spokenChars >= totalSpeechChars) 전체 글자
     */
    fun mapSpokenToDisplay(displayText: String, spokenChars: Int, totalSpeechChars: Int): Int {
        if (displayText.isEmpty() || spokenChars <= 0) return 0
        if (totalSpeechChars <= 0) return displayText.length
        if (spokenChars >= totalSpeechChars) return displayText.length
        val ratio = spokenChars.toDouble() / totalSpeechChars.toDouble()
        return (displayText.length * ratio).toInt().coerceIn(0, displayText.length)
    }

    /** 1.0.49 — 실제 재생 위치 기준으로 화면에 보여 줄 글자 (mapSpokenToDisplay 결과를 잘라 반환) */
    fun visibleBySpoken(full: String, spokenChars: Int, totalSpeechChars: Int): String {
        if (full.isEmpty()) return ""
        return full.substring(0, mapSpokenToDisplay(full, spokenChars, totalSpeechChars))
    }

    /** 한 문장을 다 읽는 데 걸릴 예상 시간(ms) — 큐 간격 계산용 */
    fun estimatedSpeechMs(text: String): Long = (text.length / CHARS_PER_SECOND * 1000f).toLong()
}
