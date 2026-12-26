package com.nexus.agent.voice

import kotlin.math.abs
import kotlin.math.max

/**
 * 1.0.81 — 음성인식(STT) 맥락 자동 교정 (순수 Kotlin · Android 의존 없음 · 단위 테스트 대상).
 *
 *  사용자 요청: "음성인식 할때 맥락을 잘 읽어야 한다고" → 설정 토글 `voiceContextCorrection`.
 *
 *  - 음성 통화·호출어로 들어온 STT 문장에서 발음이 비슷해 잘못 받아쓴 낱말을
 *    **직전 대화 맥락의 고유명사·앱 이름**과 자모(초성·중성·종성) 유사도로 비교해 바로잡는다.
 *      예) 직전 대화에 "노션"이 있으면 "노선에 정리해줘" → "노션에 정리해줘"
 *          "유투브 틀어줘" → "유튜브 틀어줘"
 *          "해이 록스" / "헤이 록스" → "헤이 녹스"
 *  - 토글이 꺼져 있으면 [correct] 는 원문을 그대로 돌려준다.
 *  - 프롬프트에도 "입력은 STT 결과이므로 맥락으로 의도를 복원하라" 지침([promptInstruction])을 넣는다.
 */
object VoiceContextCorrector {

    /** 자모 유사도 기준 (2음절 0.80 · 3음절 이상 0.74) */
    const val SIMILARITY_2 = 0.80f
    const val SIMILARITY_LONG = 0.74f

    /** 흔한 STT 오인식 → 정확한 말 (문장 안에서 바로 치환) */
    private val directPhrases: List<Pair<String, String>> = listOf(
        "해이 녹스" to "헤이 녹스", "해이녹스" to "헤이 녹스", "해이 록스" to "헤이 녹스", "해이록스" to "헤이 녹스",
        "헤이 록스" to "헤이 녹스", "헤이록스" to "헤이 녹스", "헤이 눅스" to "헤이 녹스", "헤이 넉스" to "헤이 녹스",
        "헤이 눅스" to "헤이 녹스", "헤이 넉스" to "헤이 녹스", "헤이녹쓰" to "헤이 녹스", "에이 록스" to "에이 녹스",
        "유투브" to "유튜브", "유튜부" to "유튜브", "유트브" to "유튜브", "유튭" to "유튜브",
        "스포티파이" to "스포티파이", "스포티 화이" to "스포티파이", "넷플릭스" to "넷플릭스", "넷플릭" to "넷플릭스",
        "인스타 그램" to "인스타그램", "인스타그렘" to "인스타그램", "카카오 톡" to "카카오톡", "카카오톡" to "카카오톡",
        "노쇼" to "노션", "노숀" to "노션", "노션" to "노션", "디스코드" to "디스코드", "디스 코드" to "디스코드",
        "텔레그램" to "텔레그램", "텔레 그램" to "텔레그램", "제미나이" to "제미나이", "제미 나이" to "제미나이",
        "챗지피티" to "챗지피티", "챗 지피티" to "챗지피티", "클로드" to "클로드", "블래키" to "블래키", "블레이키" to "블래키",
        "와이파이" to "와이파이", "와이 화이" to "와이파이", "블루투스" to "블루투스", "블루 투스" to "블루투스",
        "배달의 민족" to "배달의민족", "쿠팡" to "쿠팡",
    )

    /** 맥락에 없어도 늘 앱·서비스 이름으로 바로잡을 낱말 (자모 유사도 0.80 이상일 때만) */
    private val builtinVocab: List<String> = listOf(
        "녹스", "유튜브", "카카오톡", "인스타그램", "스포티파이", "넷플릭스", "노션", "디스코드", "텔레그램",
        "쿠팡", "배달의민족", "블래키", "제미나이", "클로드", "챗지피티", "네이버", "크롬", "캘린더",
        "알람", "타이머", "스크린샷", "와이파이", "블루투스", "유튜브뮤직", "지니뮤직", "멜론",
    )

    /** 일상 단어가 우연히 앱 이름과 비슷해 바뀌지 않도록 막는 흔한 말들 */
    private val commonWords: Set<String> = setOf(
        "노선", "녹차", "녹음", "노트", "노란", "노을", "노력", "노래", "노인", "노동", "노포", "녹아", "녹여", "녹화",
        "클론", "코드", "크롬북", "타이머", "알림", "알람", "와이퍼", "블록", "블루", "쿠폰", "쿠키", "배달", "민족",
        "정리", "노출", "녹색", "녹지", "녹다", "녹고", "노고", "노력", "노하우", "스포", "스포츠", "포티", "파이",
        "인사", "인스타", "텔레", "그램", "디스", "코드", "제미", "나이", "챗봇", "지피", "클로", "블랙", "블레이",
        "캘린더", "시간", "오늘", "내일", "어제", "지금", "여기", "거기", "그거", "이거", "저거",
    )

    /** 이번 음성 요청에 함께 넣을 프롬프트 지침 */
    fun promptInstruction(): String =
        "# 음성인식(STT) 맥락 교정\n" +
            "- 이번 사용자 입력은 음성인식(STT) 결과이므로 발음이 비슷한 오인식(예: \"유투브\", \"노선\", \"헤이 록스\", 잘못 받아쓴 고유명사·숫자)이 섞여 있을 수 있다.\n" +
            "- 직전 대화 맥락·고유명사·앱 이름·최근에 다루던 주제를 우선해서 사용자의 실제 의도를 복원해 해석하고 답하라.\n" +
            "- 오인식이라고 확실히 알 수 있으면 자연스럽게 바로잡아 응답하되, 추측이면 짧게 확인하라. 사소한 발음 오류를 지적하며 되묻지 말고 의도대로 진행하라."

    // ─────────── 자모 유사도 ───────────

    /** 한글 음절을 초성·중성·종성 자모로 풀어 비교용 문자열로 만든다 (영문·숫자는 소문자 그대로) */
    fun jamo(text: String): String = buildString {
        for (c in text.trim().lowercase()) {
            if (c in '\uAC00'..'\uD7A3') {
                val i = c.code - 0xAC00
                append((0x1100 + i / 588).toChar())
                append((0x1161 + (i % 588) / 28).toChar())
                append((0x11A7 + i % 28).toChar())
            } else if (c.isLetterOrDigit()) {
                append(c)
            }
        }
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    /** 자모 단위 유사도 0~1 (1이면 완전히 같음) */
    fun jamoSimilarity(a: String, b: String): Float {
        val x = jamo(a)
        val y = jamo(b)
        val maxLen = max(x.length, y.length)
        if (maxLen == 0) return 0f
        return (1f - levenshtein(x, y).toFloat() / maxLen).coerceIn(0f, 1f)
    }

    // ─────────── 교정 ───────────

    /** 문장 안의 직접 치환표부터 적용한다 (긴 표현 우선) */
    fun applyDirect(text: String): String {
        var out = text
        for ((from, to) in directPhrases.sortedByDescending { it.first.length }) {
            if (from == to) continue
            // 영문·한글 혼합은 공백 차이를 무시하고 치환하도록 정규식 대신 단순 치환 + 띄어쓰기 변형
            if (out.contains(from)) out = out.replace(from, to)
        }
        return out
    }

    /** 직전 대화 맥락에서 고유명사 후보 낱말을 뽑는다 */
    fun contextVocab(recentTurns: List<Pair<String, String>>): Set<String> {
        val out = LinkedHashSet<String>()
        val joined = recentTurns.takeLast(6).joinToString("\n") { it.second }
        for (tok in joined.split(Regex("[^\\p{L}\\p{N}]+"))) {
            val w = tok.trim()
            if (w.length in 2..8 && w.any { it in '\uAC00'..'\uD7A3' } && w !in commonWords) out.add(w)
        }
        return out
    }

    private fun isHangulWord(tok: String): Boolean = tok.length >= 2 && tok.all { it in '\uAC00'..'\uD7A3' || it.isLetterOrDigit() } && tok.any { it in '\uAC00'..'\uD7A3' }

    /**
     * STT 문장을 맥락에 맞게 교정한다.
     * @param recentTurns (화자, 발화) 목록 — 오래된 순. 마지막 6턴을 맥락으로 쓴다
     * @param enabled 설정 토글 (`Settings.voiceContextCorrection`) — false 면 원문 그대로
     */
    fun correct(text: String, recentTurns: List<Pair<String, String>> = emptyList(), enabled: Boolean = true): String {
        if (!enabled) return text
        val src = text.trim()
        if (src.isEmpty()) return src
        var working = applyDirect(src)
        val ctxVocab = contextVocab(recentTurns)
        val vocab = LinkedHashSet<String>().apply { addAll(ctxVocab); addAll(builtinVocab) }
        // 단어 토큰만 비교해 자모 유사도가 높은 낱말을 맥락의 정확한 낱말로 바꾼다
        working = Regex("[\\p{L}\\p{N}]+").replace(working) { m ->
            val tok = m.value
            if (!isHangulWord(tok)) return@replace tok
            if (tok in vocab) return@replace tok
            if (tok in commonWords) {
                // 맥락에 그 낱말과 유사한 앱·고유명사가 직접 언급된 경우만 바꾼다 (예: 대화에 "노션"이 있으면 "노선" → "노션")
                if (ctxVocab.isEmpty()) return@replace tok
            }
            val fromContext = ctxVocab.any { it == tok }
            if (fromContext) return@replace tok
            var best: String? = null
            var bestScore = 0f
            for (cand in vocab) {
                if (cand == tok) continue
                if (abs(cand.length - tok.length) > 1) continue
                val inCtx = cand in ctxVocab
                val threshold = if (inCtx) (if (tok.length <= 2) SIMILARITY_2 else SIMILARITY_LONG) else SIMILARITY_2
                // 맥락 낱말은 흔한 일상어(commonWords)는 건드리지 않는다 — 맥락에 정확히 그 앱 이름이 있을 때만
                if (tok in commonWords && !inCtx) continue
                val score = jamoSimilarity(tok, cand)
                if (score >= threshold && score > bestScore) {
                    best = cand
                    bestScore = score
                }
            }
            best ?: tok
        }
        return working.replace(Regex("\\s+"), " ").trim()
    }
}
