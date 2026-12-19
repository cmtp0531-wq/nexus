package com.nexus.agent.data

/** 1.0.23 — 지난 대화방 제목·메시지 본문 실시간 키워드 검색 결과 한 줄 */
data class ChatSearchHit(
    val session: ChatSession,
    val titleMatch: Boolean,
    val snippet: String,
    val matches: Int,
)

/** 채팅검색 순수 로직 (대화 제목 + 모든 메시지 본문, 대소문자 무시) */
object ChatSearch {

    fun makeSnippet(text: String, index: Int, len: Int, radius: Int = 44): String {
        val flat = text.replace(Regex("\\s+"), " ").trim()
        if (flat.isEmpty()) return ""
        val rawQ = text.substring(index.coerceIn(0, text.length), (index + len).coerceIn(0, text.length)).trim()
        val q = rawQ.lowercase()
        val flatLower = flat.lowercase()
        val found = if (q.isNotEmpty()) flatLower.indexOf(q) else -1
        val at = (if (found >= 0) found else index.coerceIn(0, flat.length)).coerceIn(0, flat.length)
        val qlen = if (found >= 0) q.length else len.coerceAtLeast(0)
        val start = (at - radius).coerceAtLeast(0)
        val end = (at + qlen + radius).coerceAtMost(flat.length)
        return (if (start > 0) "…" else "") + flat.substring(start, end) + (if (end < flat.length) "…" else "")
    }

    /**
     * 세션 목록에서 [rawQuery] 가 제목이나 메시지 본문에 들어간 대화를 찾는다.
     * 맞은 횟수가 많은 순 → 최근 수정 순.
     */
    fun search(sessions: List<ChatSession>, rawQuery: String, limit: Int = 60): List<ChatSearchHit> {
        val q = rawQuery.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        return sessions.mapNotNull { s ->
            val titleHit = s.title.lowercase().contains(q)
            var count = 0
            var snippetText = ""
            var firstPos = -1
            var firstLen = 0
            var firstText = ""
            for (m in s.messages) {
                val t = m.text
                val lower = t.lowercase()
                var idx = lower.indexOf(q)
                while (idx >= 0) {
                    count++
                    if (firstPos < 0) { firstPos = idx; firstLen = q.length; firstText = t }
                    idx = lower.indexOf(q, idx + q.length.coerceAtLeast(1))
                }
            }
            if (!titleHit && count == 0) return@mapNotNull null
            snippetText = if (firstPos >= 0) makeSnippet(firstText, firstPos, firstLen) else ""
            ChatSearchHit(s, titleHit, snippetText, count + if (titleHit) 1 else 0)
        }
        .sortedWith(compareByDescending<ChatSearchHit> { it.matches }.thenByDescending { it.session.updatedAt })
        .take(limit)
    }
}
