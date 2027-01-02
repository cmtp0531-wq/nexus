package com.nexus.agent.agent

/**
 * NOX 1.0.124 — 공통 `<bubble>` 태그 파서·스트리퍼 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 * 사용자 제보(캡처): 채팅 말풍선에 `"<bubble>응, 1초 동안 딱 15번 찍었어. 더 빠르게 해볼까? </bubble>"` 가
 * 태그째 그대로 노출됐다.
 * 모든 최종 AI 답변 · 스트리밍 조각 · TaskQuickAck · 일반 대화 · 기기 조작 done.answer · 저장·표시 경로가
 * 이 공통 파서를 거치게 해서:
 *   - `<bubble>…</bubble>` 가 1개면 태그를 벗기고 본문만 깔끔하게 표시
 *   - 2개 이상이면 각각의 본문 말풍선으로 정상 분리
 *   - 닫히지 않은 `<bubble>` / 짝 없는 `</bubble>` / 스트리밍 중 부분 토큰(`<bub`…)까지 100% 제거
 */
object BubbleTags {

    /** 완성된 `<bubble>` · `</bubble>` · `< / bubble >` · 대소문자 변형 (짝을 따지지 않는 제거용) */
    val TAG: Regex = Regex("""(?i)<\s*/?\s*bubble\s*>""")

    /** 짝을 이룬 `<bubble>...</bubble>` — 안쪽은 최소 매칭 */
    private val PAIR: Regex = Regex("""(?i)<\s*bubble\s*>(.*?)<\s*/\s*bubble\s*>""")

    /** `>` 없이 끊긴 `<bubble` · `</bubble` 잔여 조각 */
    private val LOOSE_BUBBLE: Regex = Regex("""(?i)<\s*/?\s*bubble\b""")

    /** 말풍선 구분선 */
    private const val DASH_SEP = "\n\n---\n\n"

    /** 스트리밍 중 끝에 걸린 `<bubble>` 태그의 부분 토큰 prefix (공백 제거 · 소문자 기준) */
    private val PARTIAL_PREFIXES: Set<String> = setOf(
        "<", "</", "<b", "</b", "<bu", "</bu", "<bub", "</bub",
        "<bubb", "</bubb", "<bubbl", "</bubbl", "<bubble", "</bubble",
    )

    /** `<bubble>` 계열 태그가 하나라도 들어 있는가 */
    fun containsTag(text: String?): Boolean {
        if (text.isNullOrEmpty() || !text.contains('<')) return false
        return TAG.containsMatchIn(text) || LOOSE_BUBBLE.containsMatchIn(text)
    }

    /**
     * 모든 `<bubble>` / `</bubble>` 태그를 100% 제거한 본문.
     *  - 짝이 있는 태그는 태그만 벗기고 안쪽 본문은 남긴다 (닫히지 않은 `<bubble>본문` → `본문`).
     *  - 짝 없는 `</bubble>` · `>` 없이 끊긴 `<bubble` 잔여 조각도 지운다.
     */
    fun strip(text: String): String {
        if (text.isEmpty()) return text
        if (!text.contains('<')) return text.trim()
        var t = TAG.replace(text, "")
        t = LOOSE_BUBBLE.replace(t, "")
        return t.trim()
    }

    /**
     * 스트리밍 중 화면에 보여 줄 조각에서 `<bubble>` 태그를 지운다.
     *  - 완성된 태그는 제거하고, 아직 `>` 가 도착하지 않은 끝부분(`<bub` · `</bub` · `<bubble` …)은 잘라 낸다.
     */
    fun stripStreaming(text: String): String {
        if (text.isEmpty()) return text
        var t = TAG.replace(text, "")
        t = LOOSE_BUBBLE.replace(t, "")
        // 끝에 걸린 부분 토큰(`<`, `<b`, `</bub`, `<bubble` …)을 잘라 낸다
        val lt = t.lastIndexOf('<')
        if (lt >= 0) {
            val tail = t.substring(lt).replace(Regex("\\s+"), "").lowercase()
            if (tail in PARTIAL_PREFIXES) t = t.substring(0, lt)
        }
        return t.trimEnd()
    }

    /**
     * `<bubble>…</bubble>` 가 2개 이상이면 각각의 본문 말풍선으로 분리하고,
     * 1개면 태그를 벗긴 본문 하나로, 태그가 없으면 `---` 구분선(있을 때만)으로 나눈다.
     * 어떤 경우에도 결과 말풍선 안에 `<bubble>` / `</bubble>` 태그가 남지 않는다.
     */
    fun split(text: String): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        val matches = PAIR.findAll(t).toList()
        if (matches.isNotEmpty()) {
            // 1.0.119 — [P2] 태그 바깥 본문도 버리지 않고 인접 말풍선에 병합한다
            val out = mutableListOf<String>()
            fun addText(s: String) {
                val x = strip(s)
                if (x.isEmpty()) return
                if (out.isEmpty()) out += x else out[out.lastIndex] = out[out.lastIndex] + "\n\n" + x
            }
            var last = 0
            for (m in matches) {
                addText(t.substring(last, m.range.first))
                val inner = strip(m.groupValues[1])
                if (inner.isNotEmpty()) out += inner
                last = m.range.last + 1
            }
            addText(t.substring(last))
            val cleaned = out.filter { it.isNotBlank() }
            if (cleaned.isNotEmpty()) return cleaned
        }
        // 닫히지 않은 <bubble> · 짝 없는 </bubble> 잔여 태그도 100% 제거
        val stripped = strip(t)
        if (stripped.isEmpty()) return emptyList()
        if (stripped.contains(DASH_SEP)) {
            val parts = stripped.split(DASH_SEP).map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 2) return parts
        }
        return listOf(stripped)
    }
}
