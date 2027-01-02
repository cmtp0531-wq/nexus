package com.nexus.agent.agent

import java.util.Locale

/**
 * 1.0.118 — 퇴화 응답(외계어 · 시스템 프롬프트 누출 · 반복 루프 · 미완결 토막) 차단기 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 제보 (NOX 1.0.117 스크린샷):
 *   - `NOX 빠른 확인` 이 `"다라 요청을 복창하고 동은 이 다나 없이 요청을 복창하고 ..."` 처럼
 *     시스템 프롬프트의 `복창` 단어를 삼킨 채 무한 반복 루프를 돌았다.
 *   - 다른 턴에서는 `"곧 이지 없다는"` 처럼 중간에 깨진 미완결 토막이 그대로 말풍선에 나왔다.
 *
 *  작은/빠른/로컬 모델(Gemma 4 E2B · litertlm 등)은 긴 부정 지시를 거꾸로 따라 치거나 같은 어절을 무한히 반복하기 쉽다.
 *  [isDegenerate] 는 아래 신호를 하나라도 잡으면 true 를 돌려주고, 호출부는 그 응답을 화면에 띄우지 않는다.
 *   ① 프롬프트 누출 — `복창`, `말투·성격`, `2단계 본 답변`, `사용자가 방금 보낸 요청` 등 내부 지시 문구
 *   ② 같은 글자 5회 이상 연속(ㅋㅋㅋ·ㅎㅎㅎ 같은 웃음/감탄은 제외) — `어어어어어`
 *   ③ 같은 덩어리(2~10글자) 3회 이상 연속 — `다라다라다라`
 *   ④ 어절 반복 — 같은 어절 3회 연속, 또는 짧은 구간 안에서 같은 2~3어절 n-gram 이 3회 이상
 *   ⑤ 자모 찌꺼기 — `ㅁㄴㅇㄹ` 같은 무작위 자모 나열
 *   ⑥ 짧은 미완결 토막 — 문장부호 없이 조사·관형형 어미(`다는`·`는`·`을` …)로 끊긴 `곧 이지 없다는`
 */
object DegenerateTextGuard {

    /**
     * 1.0.119 — [P2] 일반 낱말 `복창` 단독 포함만으로 정상 답변을 죽이던 오탐을 없앴다.
     *  시스템 프롬프트 지시문이 새어 나온 "복합 패턴"만 잡는다 (예: "요청을 복창하고" · "복창하지 마라").
     */
    val PROMPT_LEAK_PHRASES: List<String> = listOf(
        // 1.0.129 — "복창" 단독·"복창하라" 같은 일반 대화에 나올 수 있는 낱말은 빼고, 프롬프트 누출 "구절"만 잡는다
        "요청을 복창하고",
        "요청을 복창하",
        "복창하지 마라",
        "말투·성격",
        "지침을 반드시",
        "2단계 본 답변",
        "글자 수·줄 수",
        "사용자가 방금 보낸 요청",
        "직전 대화:",
        "미리 정해 둔 문장",
        "출력 형식 (JSON",
        "완료 조건을 달성",
    )

    /** 같은 어절이 이만큼 연속되면 반복 루프로 본다 */
    const val SAME_WORD_RUN = 3
    /** 같은 글자가 이만큼 연속되면 퇴화로 본다 (웃음·감탄 문자는 제외) */
    const val SAME_CHAR_RUN = 5
    /** 같은 2~3어절 n-gram 이 이 횟수 이상 반복되면 퇴화로 본다 */
    const val NGRAM_REPEAT_LIMIT = 3
    /** 긴 글에서 우연히 겹칠 수 있는 정상 반복을 피하려고 기준을 올리는 길이 */
    const val LONG_TEXT_CHARS = 600
    const val LONG_NGRAM_REPEAT_LIMIT = 5
    /** 반복 n-gram 의 첫 등장과 마지막 등장 사이 어절 간격 상한 — 멀리 떨어진 정상 반복은 잡지 않는다 */
    const val NGRAM_MAX_SPAN_TOKENS = 24
    /** 미완결 토막으로 볼 최대 길이 */
    const val DANGLING_MAX_CHARS = 40

    /** 모델 재요청에 붙이는 보정 지침 */
    const val RETRY_SYSTEM_NOTE =
        "\n\n# 다시 쓰기\n- 방금 답이 깨진 반복문·외계어로 나왔다. 같은 말을 반복하지 말고 한국어로 짧고 분명한 정상 문장으로 다시 답하라.\n" +
            "- 내부 지시문·규칙·프롬프트 문구는 절대 출력하지 마라."

    /** 재요청까지 퇴화하면 대신 보여 주는 깔끔한 안내 */
    const val SAFE_FALLBACK_REPLY = "지금 답이 제대로 만들어지지 않아서 다시 정리해 볼게. 한 번만 다시 말해 줄래?"

    /** 퇴화 판정에서 감탄·구두점처럼 정상적으로 반복되는 글자 */
    private val IGNORED_RUN_CHARS: Set<Char> = setOf(
        'ㅋ', 'ㅎ', 'ㅠ', 'ㅜ', '~', '.', '!', '?', '…', '-', '_', '=', '*', '#', '·', '^', ')', '(', 'ㅡ', '/', '\\', ',', '"', '\'',
        // 1.0.124 — 짧은 확인 "ㅇㅇㅇㅇㅇ" 은 정상 추임새 (퇴화 반복 문자에서 제외)
        'ㅇ',
    )

    /** 1.0.119 — 복창 계열 누출은 일반 낱말과 구분되는 문장 패턴으로만 잡는다 */
    private val PROMPT_LEAK_REGEX: List<Regex> = listOf(
        // 1.0.129 — "을 복창하" 같은 넓은 패턴은 정상 문장("단어를 복창하듯")을 오탐하므로 프롬프트 누출 구절만 매칭한다
        Regex("복창하고\\s+동은|요청을\\s*복창|복창하지\\s*마라|복창하라는\\s*(?:지시|규칙)"),
    )

    private val tokenSplit = Regex("\\s+")
    private val sentencePunct = Regex("[.!?。…~]")
    private val jamoOnly = Regex("^[ㄱ-ㅎㅏ-ㅣ]+$")
    private val repeatedChunk = Regex("([\\p{L}\\p{N}]{2,10})\\1{2,}")

    /** 문장부호 없이 조사·관형형·연결 어미로 끊긴 미완결 토막의 끝 */
    private val DANGLING_ENDINGS: List<String> = listOf(
        "다는", "라는", "하는", "되는", "없는", "있는", "같은", "이런", "그런", "저런", "어떤",
        "에서는", "으로는", "에서", "부터", "까지", "에게", "으로", "처럼", "만큼", "보다", "이랑",
        "은", "는", "을", "를", "의", "에",
    )

    private fun tokens(text: String): List<String> =
        text.lowercase(Locale.ROOT).split(tokenSplit)
            .map { tok -> tok.trim { ch -> !ch.isLetterOrDigit() } }
            .filter { it.isNotBlank() }

    /** 같은 글자가 5회 이상 연속되는가 — ㅋㅋㅋ·ㅎㅎㅎ·~~~·…… 같은 정상 반복은 제외 */
    private fun hasRepeatedCharRun(text: String): Boolean {
        var prev = '\u0000'
        var run = 0
        for (ch in text) {
            if (ch == prev) {
                run++
            } else {
                prev = ch
                run = 1
            }
            if (run >= SAME_CHAR_RUN && ch !in IGNORED_RUN_CHARS && !ch.isWhitespace() && !ch.isDigit()) return true
        }
        return false
    }

    /** 같은 2~10글자 덩어리가 3회 이상 연속되는가 — `다라다라다라` (ㅋㅋㅋ·ㅎㅎㅎ 같은 웃음 글자 덩어리는 제외) */
    private fun hasRepeatedChunk(text: String): Boolean =
        repeatedChunk.findAll(text).any { m ->
            m.groupValues[1].any { ch -> ch.isLetter() && ch !in IGNORED_RUN_CHARS }
        }

    /** 같은 어절이 3회 이상 연속되는가 — `다라 다라 다라` */
    private fun hasConsecutiveWordRun(toks: List<String>): Boolean {
        var run = 1
        for (i in 1 until toks.size) {
            val cur = toks[i]
            val same = cur == toks[i - 1] && !jamoOnly.matches(cur)
            if (same) {
                run++
                if (run >= SAME_WORD_RUN) return true
            } else {
                run = 1
            }
        }
        return false
    }

    /**
     * 같은 2~3어절 n-gram 이 [limit] 회 이상 반복되는가.
     * 정상적인 긴 글에서 멀리 떨어져 우연히 반복되는 구(예: `예를 들어`)는 잡지 않도록
     * 첫 등장과의 어절 간격이 [NGRAM_MAX_SPAN_TOKENS] 안일 때만 퇴화로 판정한다.
     */
    private fun hasRepeatedNgram(toks: List<String>, n: Int, limit: Int): Boolean {
        if (toks.size < n * limit) return false
        val counts = HashMap<String, Int>()
        val firstAt = HashMap<String, Int>()
        for (i in 0..toks.size - n) {
            val window = toks.subList(i, i + n)
            if (window.sumOf { it.length } < 2) continue
            val key = window.joinToString(" ")
            val c = (counts[key] ?: 0) + 1
            counts[key] = c
            if (c == 1) firstAt[key] = i
            if (c >= limit) {
                val first = firstAt[key] ?: i
                if (i - first <= NGRAM_MAX_SPAN_TOKENS * n) return true
            }
        }
        return false
    }

    /** `ㅁㄴㅇㄹ` 같은 무작위 자모 나열이 있는가 */
    private fun hasJamoGibberish(toks: List<String>): Boolean =
        toks.any { it.length >= 4 && jamoOnly.matches(it) && it.toSet().size >= 2 }

    /** 문장부호 없이 조사·어미로 끊긴 짧은 미완결 토막인가 — `곧 이지 없다는` */
    private fun isDanglingFragment(text: String): Boolean {
        val t = text.trim()
        if (t.length !in 4..DANGLING_MAX_CHARS) return false
        if (t.contains('\n')) return false
        // 1.0.119 — [P2] 긴 글·정상 문장 오탐 완화: 두 어절 이상 이어진 토막만 미완결로 본다 (한 낱말 답변 "없는" 등은 통과)
        if (t.split(tokenSplit).count { it.isNotBlank() } < 2) return false
        // 닫는 따옴표·괄호로 끝나는 인용·목록은 미완결이 아니다
        if (t.last() in "\"'’”)]}>") return false
        if (sentencePunct.containsMatchIn(t)) return false
        if (!t.last().isLetter()) return false
        val lastToken = t.split(tokenSplit).lastOrNull().orEmpty().trim { !it.isLetterOrDigit() }.lowercase(Locale.ROOT)
        if (lastToken.length < 2) return false
        // 한국어 토막만 대상으로 한다 (영문·숫자 토막은 건드리지 않는다)
        if (lastToken.none { it in '가'..'힣' }) return false
        return DANGLING_ENDINGS.any { end -> lastToken.endsWith(end) && lastToken.length > end.length }
    }

    /** 퇴화(외계어·프롬프트 누출·반복 루프·미완결 토막) 응답인가 */
    fun isDegenerate(text: String?): Boolean {
        val t = text?.trim().orEmpty()
        if (t.length < 2) return false
        // ① 시스템 프롬프트 누출 (1.0.119 — 일반 낱말 복창 단독은 제외, 복합 패턴만)
        if (PROMPT_LEAK_PHRASES.any { t.contains(it) }) return true
        if (PROMPT_LEAK_REGEX.any { it.containsMatchIn(t) }) return true
        // ② 같은 글자 5회 이상 연속
        if (hasRepeatedCharRun(t)) return true
        // ③ 같은 덩어리 3회 이상 연속
        if (hasRepeatedChunk(t)) return true
        val toks = tokens(t)
        // ④ 어절·n-gram 반복
        if (toks.size >= SAME_WORD_RUN) {
            if (hasConsecutiveWordRun(toks)) return true
            val limit = if (t.length >= LONG_TEXT_CHARS) LONG_NGRAM_REPEAT_LIMIT else NGRAM_REPEAT_LIMIT
            if (hasRepeatedNgram(toks, 2, limit) || hasRepeatedNgram(toks, 3, limit)) return true
        }
        // ⑤ 자모 찌꺼기
        if (hasJamoGibberish(toks)) return true
        // ⑥ 짧은 미완결 토막 (1.0.119 — 긴 글은 정상 답변으로 보고 건너뛴다)
        if (t.length <= LONG_TEXT_CHARS && isDanglingFragment(t)) return true
        return false
    }

    /** 정상이면 다듬은 텍스트, 비었거나 퇴화면 null */
    fun cleanOrNull(text: String?): String? {
        val t = text?.trim().orEmpty()
        if (t.isEmpty()) return null
        if (isDegenerate(t)) return null
        return t
    }
}

/**
 * 1.0.124 — 짧은 확인·추임새("ㅇ" · "?" · "ㅋㅋ" · "응" 등) 전용 안전 가드 (순수 Kotlin · 단위 테스트 대상).
 *
 * 사용자 제보(캡처): 짧은 확인·추임새에 빈 응답/파싱 실패로 "지금 답이 제대로 만들어지지 않아서..." 가 떴다.
 *  - [isShortReaction] 이 true 인 사용자 메시지에는 긴 재요청·실패 문구 대신 [naturalFallback] 의 자연스러운 짧은 답으로 끝낸다.
 */
object ShortReplyGuard {

    /** 그 자체로 짧은 확인·추임새가 되는 한 마디 */
    val TOKENS: Set<String> = setOf(
        "ㅇ", "ㅇㅇ", "ㅇㅇㅇ", "응", "응응", "어", "어어", "네", "네네", "예", "웅", "웅웅", "ㅇㅋ", "ok", "okay",
        "ㅋ", "ㅋㅋ", "ㅋㅋㅋ", "ㅎ", "ㅎㅎ", "ㅎㅎㅎ", "?", "??", "??!", "?!", "헐", "오", "아", "진짜", "ㄹㅇ", "ㄱㄱ", "굿", "머", "뭐",
    )

    private val laughOrJamoOnly = Regex("^[ㅋㅎㅇ\\s?!.~]+$")

    /** 짧은 확인·추임새인가 (앞뒤 공백·문장부호 무시 · 최대 8글자) */
    fun isShortReaction(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty() || t.length > 8) return false
        val norm = t.lowercase().replace(Regex("[\\s.,!~?？…]"), "")
        if (norm.isEmpty()) return t.contains('?') || t.contains('!')
        if (norm in TOKENS) return true
        if (laughOrJamoOnly.matches(t) && (t.contains('ㅋ') || t.contains('ㅎ') || t.contains('?') || t.contains('!') || t.contains('ㅇ') && t.length >= 2)) return true
        return false
    }

    /** 짧은 확인·추임새에 모델 답이 비거나 퇴화했을 때 대신 보여 줄 자연스러운 짧은 답 */
    fun naturalFallback(userText: String): String {
        val t = userText.trim()
        return when {
            t.contains('?') || t.contains('？') -> "응? 왜?"
            t.contains('ㅋ') -> "ㅋㅋ 왜?"
            t.contains('ㅎ') -> "ㅎㅎ 왜?"
            t == "뭐" || t == "머" -> "그냥 있어. 왜?"
            else -> "응, 말해 줘."
        }
    }
}
