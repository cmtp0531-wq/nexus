package com.nexus.agent.voice

/**
 * 1.0.56 — 호출어("헤이 녹스" · "녹스야" · "녹스") 인식 순수 로직 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  - 기본 호출어는 "녹스"다. "헤이 녹스", "오케이 녹스", "녹스야", "녹스", "hey nox", "nox" 와
 *    한국어 음성인식이 흔히 흘리는 변형("록스" · "노스" · "넥서스" · "녹쓰" 등)을 호출어로 본다.
 *  - 사용자가 다른 호출어(예: "자비스")를 넣으면 "헤이 자비스", "자비스야", "자비스아", "자비스" 처럼
 *    앞 인사말과 뒤 호칭을 유연하게 붙여도 매칭한다.
 *  - 호출어는 문장 맨 앞에 와야 한다(대화 중간에 스친 이름으로 오탐하지 않기 위해).
 *  - "헤이 녹스 오늘 날씨 어때" 처럼 호출어 뒤에 바로 명령이 붙으면 [stripWakeWord] 로
 *    "오늘 날씨 어때" 만 떼어 낼 수 있다.
 */
object WakeWordMatcher {

    const val DEFAULT_WAKE_WORD = "녹스"

    /** 호출어 앞에 붙을 수 있는 인사말·추임새 (정규화된 소문자·공백 없음). 맨 끝의 "" 는 인사말 없이 바로 부르는 경우 */
    private val PREFIXES = listOf(
        "헤이", "해이", "헤", "오케이", "에이", "야", "하이", "hey", "okay", "ok", "hi", "",
    )

    /**
     * 1.0.65 — 호출어 앞에 흔히 딸려 오는 추임새·머뭇거림 ("어 녹스야" · "음… 녹스" · "저기 녹스").
     *  - 음성인식이 맨 앞에 "음"·"어"·"아"·"저기"·"저"·"있잖아" 등을 붙여도 호출어를 놓치지 않게 한다.
     *  - 긴 것부터 먼저 소비한다 ("있잖아" → "이", "저기" → "저").
     */
    private val FILLERS = listOf("있잖아", "그러니까", "저기요", "저기", "잠깐", "음", "어", "아", "저", "에", "이")

    /** 1.0.65 — 앞 추임새는 최대 2개까지 연달아 붙을 수 있다 ("어 음 녹스야") */
    private const val MAX_FILLERS = 2

    /** 호출어 뒤에 공백 없이 붙는 호칭 조사 (녹스야 · 녹스아 · 자비스야 …) */
    private const val VOCATIVE_SUFFIXES = "야아이여요씨"

    /**
     * 기본 호출어 "녹스" / "nox" 로 들렸을 때 음성인식 오인식까지 포함한 변형들.
     * 1.0.81 — "헤이 녹스"만 부르고 멈출 때 SpeechRecognizer 가 흔히 놓치는 변형("헤이 록스"·"헤이 눅스"·"헤이 넉스"·
     *          "해이 녹스"·"에이 녹스"·"hey nox"·"hey knox"·"hey knocks"·"a nox" 등)을 모두 허용한다.
     *          ("헤이/해이/에이" 접두어 + 아래 변형들의 조합으로 매칭된다)
     */
    private val DEFAULT_VARIANTS = listOf(
        "녹스", "녹쓰", "녹수", "녹서", "녹소", "록스", "노스", "넥서스", "넥스", "눅스", "넉스", "놕스", "녹쓰",
        "nox", "noks", "knox", "knocks", "nocks", "anox", "nokseu", "noxt",
    )

    /** 표시·저장용 호출어 정리: 비어 있으면 기본 "녹스" */
    fun effectiveWakeWord(raw: String?): String =
        raw?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_WAKE_WORD

    /** 소문자로 바꾸고 글자·숫자만 남긴다 ("Hey, Nox!" → "heynox") */
    fun normalize(text: String): String = buildString {
        for (c in text) {
            val l = c.lowercaseChar()
            if (l.isLetterOrDigit()) append(l)
        }
    }

    private fun variantsFor(wakeWord: String): List<String> {
        val w = normalize(effectiveWakeWord(wakeWord))
        if (w.isEmpty()) return DEFAULT_VARIANTS
        return if (w == normalize(DEFAULT_WAKE_WORD) || w == "nox") DEFAULT_VARIANTS else listOf(w)
    }

    /** 정규화 문자와 원문 위치를 함께 들고 다니기 위한 내부 표현 */
    private data class NormChar(val ch: Char, val at: Int)

    private fun normalizeWithPositions(text: String): List<NormChar> {
        val out = ArrayList<NormChar>(text.length)
        for ((i, c) in text.withIndex()) {
            val l = c.lowercaseChar()
            if (l.isLetterOrDigit()) out.add(NormChar(l, i))
        }
        return out
    }

    /**
     * 호출어가 문장 맨 앞(인사말 접두어 포함)에 있으면 그 호출어 표현이 끝난 "정규화 인덱스"를,
     * 없으면 -1을 돌려준다.
     */
    private fun matchEnd(norm: List<NormChar>, wakeWord: String): Int {
        if (norm.isEmpty()) return -1
        val s = buildString { norm.forEach { append(it.ch) } }
        val variants = variantsFor(wakeWord).sortedByDescending { it.length }
        // 1.0.65 — 후보 시작 위치: 0(추임새 없음) + 앞 추임새를 최대 MAX_FILLERS 개까지 소비한 위치
        val starts = ArrayList<Int>(MAX_FILLERS + 1)
        starts.add(0)
        var p = 0
        var used = 0
        while (used < MAX_FILLERS) {
            val next = FILLERS.firstOrNull { f -> s.startsWith(f, p) && p + f.length < s.length } ?: break
            p += next.length
            starts.add(p)
            used++
        }
        for (start in starts) {
            for (prefix in PREFIXES) {
                if (!s.startsWith(prefix, start)) continue
                val pos = start + prefix.length
                if (pos >= s.length) continue
                for (v in variants) {
                    if (!s.startsWith(v, pos)) continue
                    var end = pos + v.length
                    if (end < norm.size) {
                        val attached = norm[end].at == norm[end - 1].at + 1
                        val ch = norm[end].ch
                        if (attached && ch in VOCATIVE_SUFFIXES) {
                            // 호출어 뒤에 공백 없이 붙은 호칭 조사(야·아·이·여·요·씨)는 호출어의 일부로 본다.
                            end++
                        } else if (attached) {
                            // "노스페이스" · "noxious" 처럼 호출어로 시작하는 더 긴 낱말은 호출어가 아니다
                            // ("녹스 야구 보여줘" 처럼 띄어 쓴 명령은 이 경우가 아니라서 그대로 통과한다)
                            continue
                        }
                    }
                    return end
                }
            }
        }
        return -1
    }

    /** 인식 문장이 호출어로 시작하는지 */
    fun matches(recognizedText: String, wakeWord: String = DEFAULT_WAKE_WORD): Boolean {
        if (recognizedText.isBlank()) return false
        val norm = normalizeWithPositions(recognizedText)
        return matchEnd(norm, wakeWord) >= 0
    }

    /**
     * 1.0.82 — SpeechRecognizer 후보 여러 개(EXTRA_MAX_RESULTS) 중 호출어로 시작하는 첫 후보를 고른다.
     * 배경 음악에 묻혀 1순위 후보가 흔들려도 2·3순위에 호출어가 있으면 살린다.
     */
    fun firstMatching(candidates: List<String>?, wakeWord: String = DEFAULT_WAKE_WORD): String? =
        candidates?.firstOrNull { matches(it, wakeWord) }

    /**
     * 호출어를 떼고 뒤에 이어진 명령만 돌려준다.
     *  - 호출어만 불렀으면 "" (앱은 깨어나서 음성 듣기를 시작한다).
     *  - "헤이 녹스 오늘 날씨 어때" → "오늘 날씨 어때".
     *  - 호출어가 없으면 원문을 정리한 그대로 돌려준다.
     */
    fun stripWakeWord(recognizedText: String, wakeWord: String = DEFAULT_WAKE_WORD): String {
        val trimmed = recognizedText.trim()
        if (trimmed.isEmpty()) return ""
        val norm = normalizeWithPositions(trimmed)
        val end = matchEnd(norm, wakeWord)
        if (end < 0) return trimmed
        if (end >= norm.size) return ""
        val startOrig = norm[end].at
        return trimmed.substring(startOrig).trim().trimStart(',', '.', '!', '?', '~', '…', ':', ';', '-').trim()
    }
}
