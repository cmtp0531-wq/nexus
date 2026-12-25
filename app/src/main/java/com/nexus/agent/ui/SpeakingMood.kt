package com.nexus.agent.ui

/**
 * 1.0.74 — 말할 때 답변 문맥에 맞는 표정(Mood)을 고르는 순수 함수 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  - AI 가 붙인 `[mood:…]` 태그가 있으면 그 태그가 우선이고, 태그가 없는 응답(특히 통화 FAST 응답)은
 *    이 함수가 본문을 읽어 표정을 고른다.
 *  - 평소·일반 대화는 차분한 기본 표정([NEUTRAL] = [Mood.IDLE], 눈웃음 없음).
 *  - 집중·계산·풀이 → 찌푸린 [Mood.FOCUSED] / [Mood.THINKING], 놀람·반전 → [Mood.SURPRISED],
 *    미안·아쉬움 → [Mood.APOLOGETIC], 궁금·질문(CURIOUS) → [Mood.INTERESTED],
 *    단호·경고 → [Mood.SERIOUS] / [Mood.CAUTIOUS].
 *  - 웃는 표정(HAPPY·EXCITED·WELCOMING 등)은 고르지 않는다 (그 표정들도 1.0.74 부터는 차분한 기본 눈으로 그려진다).
 */
object SpeakingMood {
    /** 일반 대화의 기본 표정 — NOX 에는 NEUTRAL 이라는 이름이 없어 IDLE 이 기본/중립 눈이다 */
    val NEUTRAL: Mood = Mood.IDLE

    private val APOLOGY = listOf("미안", "죄송", "사과", "잘못했", "내 잘못", "실수했", "아쉽", "유감", "안타깝")
    private val SURPRISE = listOf("헐", "세상에", "어머", "놀랍", "놀라", "깜짝", "뜻밖", "의외", "반전", "예상 못", "상상도 못", "말도 안 되")
    private val FOCUS = listOf(
        "계산", "풀이", "풀어", "공식", "방정식", "증명", "정리하면", "계산하면", "구하면", "구해", "값은", "답은",
        "분수", "소수", "집중", "정확히", "더하기", "빼기", "곱하기", "나누기",
    )
    private val REASON = listOf("따라서", "그러므로", "먼저", "단계", "분석", "검토", "살펴보면", "확인해 보면", "생각해 보면", "정리하자면")
    private val CURIOUS = listOf("궁금", "왜 ", "어떻게", "뭐지", "뭘까", "무엇", "알고 싶", "있을까", "일까", "까닭", "이유는")
    private val CAUTION = listOf("조심", "위험", "주의", "경고")
    private val FIRM = listOf("반드시", "절대", "금지", "하면 안", "하지 마", "중요하", "단호")
    private val THANKS = listOf("고마워", "고맙", "감사")

    private val MATH_EXPR = Regex("[0-9０-９]\\s*[-+×÷=*/]\\s*[0-9０-９]")
    private val SURPRISE_PUNCT = Regex("[?!][?!]")

    /** AI 본문에서 표정 태그·코드·대본을 걷어 내고 문맥 판별에 쓸 글만 남긴다 */
    fun cleanForContext(text: String): String = text
        .replace(Regex("```[\\s\\S]*?```"), " ")
        .replace(Regex("\\[tts_script\\][\\s\\S]*?(\\[/tts_script\\]|$)"), " ")
        .replace(Regex("\\[mood:[^\\]]*\\]", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\[react:[^\\]]*\\]", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("[#*_>|`]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** 답변 본문 → 말할 때의 맥락 표정 (순수 함수) */
    fun infer(rawText: String): Mood {
        val t = cleanForContext(rawText)
        if (t.isEmpty()) return NEUTRAL
        val lower = t.lowercase()
        fun hasAny(words: List<String>) = words.any { lower.contains(it) }
        return when {
            hasAny(APOLOGY) -> Mood.APOLOGETIC
            hasAny(SURPRISE) || SURPRISE_PUNCT.containsMatchIn(t) -> Mood.SURPRISED
            hasAny(FOCUS) || MATH_EXPR.containsMatchIn(t) -> Mood.FOCUSED
            hasAny(REASON) -> Mood.THINKING
            hasAny(CAUTION) -> Mood.CAUTIOUS
            hasAny(FIRM) -> Mood.SERIOUS
            hasAny(CURIOUS) || t.endsWith("?") -> Mood.INTERESTED
            hasAny(THANKS) -> Mood.GRATEFUL
            else -> NEUTRAL
        }
    }

    /** AI 가 붙인 `[mood:…]` 태그가 있으면 그 태그, 없으면 본문 문맥으로 고른다 */
    fun resolve(tagMood: Mood?, text: String): Mood = tagMood ?: infer(text)
}
