package com.nexus.agent.agent

/**
 * 1.0.52 — 글을 다 쓴 뒤 앱이 직접 재고 살펴보는 순수 로직.
 * AI 는 자기가 쓴 글의 글자 수를 정확히 세지 못한다. 그래서 분량은 여기서 세고, 어긋난 만큼만 다시 고치게 한다.
 */
object WritingCheck {
    enum class Unit(val label: String) { CHARS("자"), CHARS_NO_SPACE("자(공백 제외)"), BYTES("바이트") }

    /** [min]~[max] 사이에 들어와야 한다. 넘으면 안 되는 제한([strict])은 조금 여유를 두고 맞춘다 */
    data class Limit(val target: Int, val unit: Unit, val min: Int, val max: Int, val strict: Boolean)

    fun parseLimit(goal: String): Limit? {
        val m = Regex("(\\d[\\d,]*)\\s*(바이트|byte|bytes|자|글자)(?![가-힣]*(?:리|소서|격))\\s*(이내|이하|미만|안으로|안에|까지|넘지|이상|내외|정도|가량|쯤)?", RegexOption.IGNORE_CASE)
            .findAll(goal).firstOrNull { (it.groupValues[1].replace(",", "").toIntOrNull() ?: 0) >= 50 } ?: return null
        val n = m.groupValues[1].replace(",", "").toInt()
        if (n > 60_000) return null
        val bytes = m.groupValues[2].lowercase().let { it == "바이트" || it.startsWith("byte") }
        val noSpace = Regex("공백\\s?(?:을\\s?)?(?:제외|빼고|미포함)|띄어쓰기\\s?(?:제외|빼고)").containsMatchIn(goal)
        val unit = if (bytes) Unit.BYTES else if (noSpace) Unit.CHARS_NO_SPACE else Unit.CHARS
        return when (m.groupValues[3]) {
            "이상" -> Limit(n, unit, n, (n * 1.3).toInt(), false)
            "내외", "정도", "가량", "쯤" -> Limit(n, unit, (n * 0.9).toInt(), (n * 1.1).toInt(), false)
            // 바이트 제한은 입력칸이 막는 한도라 늘 넘으면 안 된다. 세는 방식 차이에 대비해 조금 덜 채운다
            "이내", "이하", "미만", "안으로", "안에", "까지", "넘지" -> Limit(n, unit, (n * 0.85).toInt(), (n * 0.98).toInt(), true)
            else -> if (bytes) Limit(n, unit, (n * 0.88).toInt(), (n * 0.98).toInt(), true) else Limit(n, unit, (n * 0.9).toInt(), (n * 1.1).toInt(), false)
        }
    }

    /** 나이스 방식: 한글 등 3바이트, 영문·숫자·공백 1바이트, 줄바꿈 2바이트 */
    fun bytes(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            n += when { cp == '\n'.code -> 2; cp == '\r'.code -> 0; cp < 0x80 -> 1; cp < 0x800 -> 2; cp < 0x10000 -> 3; else -> 4 }
            i += Character.charCount(cp)
        }
        return n
    }

    fun measure(text: String, unit: Unit): Int = when (unit) {
        Unit.BYTES -> bytes(text.trim())
        Unit.CHARS -> text.trim().count { it != '\n' && it != '\r' }
        Unit.CHARS_NO_SPACE -> text.count { !it.isWhitespace() }
    }

    private val box = Regex("\\{boxstart:?([^}]*)\\}([\\s\\S]*?)\\{boxend\\}")

    /** 앞뒤 안내 문장을 뺀 글 본문만 (분량은 이것으로 잰다) */
    fun bodyOf(answer: String): String = box.find(answer)?.groupValues?.get(2)?.trim() ?: answer.trim()

    fun replaceBody(answer: String, body: String): String {
        val m = box.find(answer) ?: return body
        return answer.substring(0, m.range.first) + "{boxstart:" + m.groupValues[1] + "}\n" + body.trim() + "\n{boxend}" + answer.substring(m.range.last + 1)
    }

    private val cliches = listOf(
        "결론적으로", "요약하자면", "다양한 측면", "하는 것이 중요하다", "하는 것이 중요합니다", "빼놓을 수 없", "그 어느 때보다", "단순한 .{1,12} 이상의", "단순히 .{1,20}(?:이|가) 아니라",
        "새로운 지평", "초석", "나침반", "시너지", "패러다임", "한 걸음 더 나아가", "에 대해 알아보", "살펴보겠습니다", "여정", "울림을 (?:준|주)", "깊은 인상", "의미 있는 시간",
        "귀추가 주목", "아무리 강조해도", "자리매김",
    ).map { Regex(it) }

    /** 고칠 만한 문체 문제. 근거가 있을 때만 돌려준다 */
    fun lint(body: String): List<String> {
        val out = ArrayList<String>()
        val hits = cliches.flatMap { r -> r.findAll(body).map { it.value } }
        if (hits.size >= 2) out += "흔한 상투어가 ${hits.size}번 나온다: ${hits.distinct().take(6).joinToString(", ")}"
        val sentences = body.split(Regex("(?<=[.!?])\\s+|\\n+")).map { it.trim() }.filter { it.length > 6 }
        // 접속어로 시작하는 문장이 지나치게 많은 글
        val conj = sentences.count { Regex("^(?:또한|그리고|하지만|그러나|따라서|이처럼|이러한|뿐만 아니라|나아가)").containsMatchIn(it) }
        if (sentences.size >= 6 && conj * 3 >= sentences.size) out += "문장 ${sentences.size}개 중 ${conj}개가 접속어로 시작한다"
        val dup = sentences.groupBy { it }.filter { it.value.size > 1 && it.key.length > 12 }.keys
        if (dup.isNotEmpty()) out += "같은 문장이 반복된다: ${dup.first().take(40)}"
        // 같은 첫 낱말로 세 문장 이상 이어지는 곳
        for (i in 2 until sentences.size) {
            val w = sentences[i].substringBefore(' ')
            if (w.length >= 2 && sentences[i - 1].substringBefore(' ') == w && sentences[i - 2].substringBefore(' ') == w) {
                out += "'$w'(으)로 시작하는 문장이 세 번 이어진다"
                break
            }
        }
        if (Regex("(?:\\.\\.\\.|…|\\(이하 생략\\)|\\(중략\\))\\s*$").containsMatchIn(body)) out += "글이 끝맺지 못하고 생략되었다"
        return out
    }

    /** 고쳐야 할 점 목록. 비어 있으면 그대로 내보낸다 */
    fun problems(body: String, limit: Limit?): List<String> {
        val out = ArrayList<String>()
        if (limit != null) {
            val n = measure(body, limit.unit)
            val u = limit.unit.label
            if (n > limit.max) out += "분량: 지금 $n$u 이다. ${limit.max}$u 이하로 ${n - limit.max}$u 넘게 줄여라. 덜 중요한 문장을 통째로 빼고 핵심 근거는 남긴다."
            if (n < limit.min) out += "분량: 지금 $n$u 이다. ${limit.min}~${limit.max}$u 가 되도록 ${limit.min - n}$u 이상 늘려라. 같은 말을 풀어 쓰지 말고 구체적인 사례와 근거를 더한다."
        }
        return out + lint(body)
    }

    /** 그래도 한도를 넘으면 문장 단위로 뒤에서부터 덜어 낸다 (문장 중간에서 자르지 않는다) */
    fun trimTo(body: String, limit: Limit): String {
        if (!limit.strict || measure(body, limit.unit) <= limit.max) return body
        var t = body.trim()
        while (measure(t, limit.unit) > limit.max) {
            val cut = t.dropLast(1).lastIndexOfAny(charArrayOf('.', '!', '?', '\n'))
            if (cut < t.length / 3) break
            t = t.substring(0, cut + 1).trimEnd()
        }
        return t
    }

    fun reviseSystem(agentName: String): String = """
너는 $agentName 의 글 편집자다. 아래 글을 지적받은 곳만 고쳐 다시 완성한다.
- 글의 주장, 사실, 말투, 형식은 그대로 둔다. 새 사실을 지어내지 않는다.
- 분량은 앱이 정확히 잰 값이니 그 숫자를 믿고 맞춘다.
- 고친 글 전체만 출력한다. 설명, 제목 표시, {boxstart} 같은 명령어는 쓰지 않는다.
""".trimIndent()

    fun reviseUser(goal: String, body: String, problems: List<String>): String =
        "# 원래 요청\n${goal.trim().take(4_000)}\n\n# 고칠 점\n${problems.joinToString("\n") { "- $it" }}\n\n# 글\n$body"
}
