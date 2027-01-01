package com.nexus.agent.agent

/**
 * 1.0.117 — 4층 뇌 구조 2층: Working Memory (작업 메모장) — 순수 Kotlin · 단위 테스트 대상.
 *
 *  앱을 옮겨 다니며 화면이 사라져도 발견한 내용을 잃지 않게, 루프 단위의 키-값 메모를 유지한다.
 *  새 도구 `add_note(text, tag)` 로 기록하고, 매 스텝 관찰 프롬프트에 현재 notes 요약(최신 항목·개수,
 *  토큰 상한 보호)을 주입해 **보고 단계에서 이전 앱을 다시 열지 않고 메모장만으로 전송/답변**하게 한다.
 *
 *  - 같은 내용(공백·대소문자 무시)은 중복 저장하지 않는다.
 *  - 항목 수 상한([MAX_NOTES])을 넘으면 가장 오래된 메모부터 덜어낸다.
 *  - 프롬프트 요약은 [maxPromptChars] 를 절대 넘지 않는다(오래된 항목부터 생략 표시).
 */
class AgentNotes(
    private val maxNotes: Int = MAX_NOTES,
    private val maxPromptChars: Int = MAX_PROMPT_CHARS,
) {
    data class Note(val tag: String, val text: String, val step: Int = 0)

    private val items = mutableListOf<Note>()
    private val seen = HashSet<String>()

    val size: Int
        @Synchronized get() = items.size

    @Synchronized
    fun isEmpty(): Boolean = items.isEmpty()

    @Synchronized
    fun snapshot(): List<Note> = items.toList()

    @Synchronized
    fun latest(): Note? = items.lastOrNull()

    @Synchronized
    fun errors(): List<Note> = items.filter { it.tag == TAG_ERROR }

    /**
     * 메모 한 건을 추가한다.
     *  - [text] 가 비어 있거나 이미 같은 내용이 있으면 추가하지 않고 false.
     *  - [tag] 는 error · fact · result · summary 중 하나(모르는 값은 fact 로 보정).
     *  - 항목이 [maxNotes] 를 넘으면 가장 오래된 것부터 밀어낸다.
     */
    @Synchronized
    fun add(text: String, tag: String = TAG_FACT, step: Int = 0): Boolean {
        val cleanText = normalizeText(text).take(MAX_TEXT_CHARS)
        if (cleanText.isEmpty()) return false
        val key = cleanText.lowercase()
        if (key in seen) return false
        val cleanTag = normalizeTag(tag)
        items += Note(cleanTag, cleanText, step)
        seen += key
        while (items.size > maxNotes) {
            val removed = items.removeAt(0)
            // 같은 텍스트가 아직 남아 있으면 키를 유지한다(중복 방지 일관성)
            val still = items.any { it.text.lowercase() == removed.text.lowercase() }
            if (!still) seen.remove(removed.text.lowercase())
        }
        return true
    }

    @Synchronized
    fun clear() {
        items.clear()
        seen.clear()
    }

    /**
     * 매 스텝 프롬프트에 넣는 notes 요약. 개수 · 최신 항목을 보여 주고 [maxPromptChars] 를 넘지 않는다.
     * 비어 있어도 "아직 메모 없음 + add_note 안내"를 돌려줘 모델이 기록 도구를 잊지 않게 한다.
     */
    @Synchronized
    fun promptSummary(): String {
        val header = "# 작업 메모 (notes · ${items.size}건)\n"
        val footer = "\n- 보고·전송 단계에서는 이전 앱을 다시 열지 말고 위 notes 내용만으로 작성하라."
        if (items.isEmpty()) {
            val empty = "- 아직 기록된 메모가 없다. 화면에서 발견한 오류·사실·결과는 add_note{\"text\":...,\"tag\":\"error|fact|result|summary\"} 로 남겨라."
            return fitToBudget(header + empty + footer, maxPromptChars)
        }
        val budget = (maxPromptChars - header.length - footer.length).coerceAtLeast(48)
        val picked = ArrayDeque<String>()
        var used = 0
        var omitted = 0
        for (i in items.indices.reversed()) {
            val n = items[i]
            val line = "- [${n.tag}] ${n.text}"
            var need = line.length + 1
            val omissionLine = "- … 이전 ${omitted + 1}건 생략\n"
            // 생략 줄이 새로 생기는 경우까지 예산에 포함한다
            if (omitted == 0 && used + need + omissionLine.length > budget) {
                omitted = i + 1
                break
            }
            if (used + need > budget) {
                omitted = i + 1
                break
            }
            picked.addFirst(line)
            used += need
        }
        val body = StringBuilder(header)
        if (omitted > 0) body.append("- … 이전 ").append(omitted).append("건 생략\n")
        picked.forEach { body.append(it).append('\n') }
        body.append(footer)
        return fitToBudget(body.toString(), maxPromptChars)
    }

    private fun fitToBudget(s: String, max: Int): String =
        if (s.length <= max) s else s.take(max.coerceAtLeast(0))

    private fun normalizeText(s: String): String =
        s.replace(Regex("\\s+"), " ").trim()

    companion object {
        const val MAX_NOTES = 24
        const val MAX_TEXT_CHARS = 400
        const val MAX_TAG_CHARS = 16
        const val MAX_PROMPT_CHARS = 900
        const val TAG_ERROR = "error"
        const val TAG_FACT = "fact"
        const val TAG_RESULT = "result"
        const val TAG_SUMMARY = "summary"
        val TAGS: Set<String> = setOf(TAG_ERROR, TAG_FACT, TAG_RESULT, TAG_SUMMARY)

        fun normalizeTag(raw: String): String {
            val t = raw.trim().lowercase().take(MAX_TAG_CHARS)
            return if (t in TAGS) t else TAG_FACT
        }
    }
}
