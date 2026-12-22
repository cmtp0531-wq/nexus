package com.nexus.agent.agent

/**
 * 1.0.52 — 코드 부분 수정(찾아 바꾸기 블록)의 순수 로직.
 *
 * 수정 요청마다 파일 전체를 다시 쓰게 하면 느리고, 길어질수록 멀쩡하던 기능이 빠지거나 끝이 잘린다.
 * 그래서 모델에게 바뀌는 곳만 아래 형식으로 받고 앱이 원본에 직접 끼워 넣는다.
 *
 * ```
 * <<<<<<< SEARCH
 * 원본 그대로의 줄들
 * =======
 * 바꿀 줄들
 * >>>>>>> REPLACE
 * ```
 */
object CodePatch {

    data class Block(val search: String, val replace: String)

    /** [code] 는 적용된 결과, [failed] 는 원본에서 자리를 찾지 못한 블록 수 */
    data class Result(val code: String, val applied: Int, val failed: Int) {
        val ok: Boolean get() = applied > 0 && failed == 0
    }

    private val head = Regex("^\\s*<{5,}\\s*SEARCH\\s*$", RegexOption.IGNORE_CASE)
    private val mid = Regex("^\\s*={5,}\\s*$")
    private val tail = Regex("^\\s*>{5,}\\s*REPLACE\\s*$", RegexOption.IGNORE_CASE)

    fun parse(raw: String): List<Block> {
        val out = mutableListOf<Block>()
        var search: MutableList<String>? = null
        var replace: MutableList<String>? = null
        for (line in raw.lines()) {
            when {
                head.matches(line) -> { search = mutableListOf(); replace = null }
                search != null && replace == null && mid.matches(line) -> replace = mutableListOf()
                replace != null && tail.matches(line) -> {
                    out += Block(search.orEmpty().joinToString("\n"), replace.joinToString("\n"))
                    search = null; replace = null
                }
                replace != null -> replace += line
                search != null -> search += line
            }
        }
        return out
    }

    fun apply(code: String, blocks: List<Block>): Result {
        var cur = code.replace("\r\n", "\n")
        var ok = 0
        var bad = 0
        for (b in blocks) {
            val next = applyOne(cur, b)
            if (next == null) bad++ else { cur = next; ok++ }
        }
        return Result(cur, ok, bad)
    }

    /** 자리를 못 찾거나 **여러 곳에 똑같이 있어 어디인지 모르면** null (엉뚱한 곳을 고치지 않는다) */
    private fun applyOne(code: String, b: Block): String? {
        if (b.search.isBlank()) return null
        val first = code.indexOf(b.search)
        if (first >= 0) {
            if (code.indexOf(b.search, first + 1) >= 0) return null
            return code.substring(0, first) + b.replace + code.substring(first + b.search.length)
        }
        // 들여쓰기·줄 끝 공백만 다르면 같은 줄로 본다
        val lines = code.split("\n")
        val want = b.search.split("\n").map { it.trim() }.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
        if (want.isEmpty()) return null
        val hits = (0..lines.size - want.size).filter { at -> want.indices.all { lines[at + it].trim() == want[it] } }
        val at = hits.singleOrNull() ?: return null
        return (lines.subList(0, at) + b.replace.split("\n") + lines.subList(at + want.size, lines.size)).joinToString("\n")
    }
}
