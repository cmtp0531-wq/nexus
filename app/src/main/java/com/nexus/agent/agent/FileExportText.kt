package com.nexus.agent.agent

import com.nexus.agent.ai.FileExportPlan

/**
 * 1.0.81 — 파일(PDF·DOCX·TXT·HTML)로 만들 본문을 정리·검증하는 순수 Kotlin 도우미 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  - 직전 대화·리서치 결과에서 문서 원본을 고른다 ([findPrior] · [contextBlock]).
 *  - LLM 출력에서 앱 전용 태그([tts_script] · {boxstart} · [mood:…]) 와 코드펜스를 걷어 낸다 ([clean]).
 *  - "맥락에 잘 맞는가"를 키워드 겹침으로 검사해 엉뚱한 가이드 글로 새는 것을 막는다 ([relevance] · [isOffTopic]).
 */
object FileExportText {

    data class Turn(val fromUser: Boolean, val text: String)
    data class PriorDoc(val title: String, val body: String)

    private val stopWords = setOf(
        "그리고", "그러면", "그래서", "하지만", "그런데", "이거", "그거", "저거", "이것", "그것", "저것", "이걸", "그걸",
        "만들어", "만들어줘", "만들라", "만들라고", "만들라구", "해줘", "해주세요", "해라", "해라고", "파일", "문서", "pdf", "docx",
        "txt", "html", "워드", "텍스트", "장", "페이지", "쪽", "짜리", "분량", "정도", "이상", "최소", "적어도", "으로", "로써",
        "위에", "위의", "아래", "방금", "아까", "이전", "앞에서", "앞서", "지금까지", "그냥", "좀", "제발", "아니", "네", "예",
        "있어", "없어", "하는", "되는", "위한", "대한", "통해", "따라", "관련", "정리", "내용", "것은", "수는", "때문", "합니다",
        "입니다", "그리고", "또는", "및", "등", "the", "and", "for", "with", "from", "that", "this", "into", "your", "you", "are",
    )

    /** LLM·직전 답변에서 앱 전용 꾸밈 태그와 코드펜스를 걷어 내 반짝이는 문서 본문만 남긴다 */
    fun clean(raw: String): String {
        var t = raw.replace("\r\n", "\n").replace('\r', '\n')
        // [tts_script]...[/tts_script] 블록 제거
        t = t.replace(Regex("(?is)\\[tts[_-]?script>?.*?(?:\\[/tts[_-]?script]|$)"), "")
        t = t.replace(Regex("(?is)<tts[_-]?script>.*?</tts[_-]?script>"), "")
        // [mood:…] · [react:…] 태그
        t = t.replace(Regex("\\[(?:mood|react|표정)\\s*:[^\\]]*]"), "")
        // {boxstart:제목} / {boxstart} / {boxend} → 안의 글은 유지
        t = t.replace(Regex("\\{boxstart(?::[^}]*)?}"), "").replace("{boxend}", "")
        // callout·steps·spoiler 등 리치 블록 태그는 글자만 남긴다
        t = t.replace(Regex("\\{(?:chart|widget|sim|quiz_mc|quiz_sa|steps|spoiler|callout)[^}]*}"), "")
        t = t.replace(Regex("\\{/(?:chart|widget|sim|quiz_mc|quiz_sa|steps|spoiler|callout)}"), "")
        // <bubble> 태그 → 줄바꿈
        t = t.replace(Regex("(?i)</?bubble>"), "\n")
        // 코드 펜스 표시 제거 (안의 글은 유지)
        t = t.replace(Regex("^```[a-zA-Z0-9_+-]*\\s*$", RegexOption.MULTILINE), "")
        t = t.trim()
        // 문서가 "네, 요청하신 …입니다." 같은 서두로 시작하면 첫 제목/문단 전 인사말 줄을 떼어 낸다
        val lines = t.split('\n').toMutableList()
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        if (lines.isNotEmpty()) {
            val first = lines.first().trim()
            val meta = Regex("^(?:알겠|네[,.!]?\\s|물론|여기|아래는|요청하신|다음은|좋아요|확인했|정리했)")
            if (meta.containsMatchIn(first) && !first.startsWith("#") && first.length < 120 && lines.size > 1) {
                lines.removeAt(0)
                while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
            }
        }
        t = lines.joinToString("\n").trim()
        t = t.replace(Regex("\\n{3,}"), "\n\n")
        return t
    }

    /** "완성" · "이하 생략" · 말줄임표 같은 미완성 꼬리 표시 */
    fun looksTruncated(text: String): Boolean {
        val tail = text.trimEnd().takeLast(160)
        return Regex("(?:\\.\\.\\.|…|이하\\s*생략|계속|다음\\s*부분|TODO|\\[생략]).{0,12}$").containsMatchIn(tail)
    }

    /** 첫 `# 제목` 줄을 문서 제목으로 떼어 내고 본문을 돌려준다 */
    fun extractTitleAndBody(text: String): Pair<String, String> {
        val lines = text.trim().split('\n').toMutableList()
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        if (lines.isEmpty()) return "" to ""
        val first = lines.first().trim()
        val m = Regex("^#\\s+(.+)$").find(first)
        if (m != null) {
            lines.removeAt(0)
            while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
            return PdfLayout.stripInline(m.groupValues[1]).take(80) to lines.joinToString("\n").trim()
        }
        return "" to text.trim()
    }

    /** 목표·요청에서 제목을 만든다. 형식·장수·동사 같은 잡음을 걷어 내고 남는 주제를 쓴다 */
    fun titleFromGoal(goal: String): String {
        var t = goal.trim()
        if (t.isEmpty()) return "NOX 문서"
        t = t.replace(Regex("(?i)(?<![a-z])pdf(?![a-z])|피디에프|docx?|txt|html?|워드|텍스트|에이치티엠엘"), " ")
        t = t.replace(Regex("(\\d{1,3})\\s*(?:장|페이지|쪽|짜리|분량)"), " ")
        t = t.replace(Regex("(?:만들어\\s*줘|만들어\\s*주세요|만들라고|만들라구|만들어|만들라|만들|생성해\\s*줘|생성해|뽑아\\s*줘|뽑아|뽑|변환해\\s*줘|변환해|바꿔\\s*줘|바꿔|저장해\\s*줘|저장해|내보내\\s*줘|출력해\\s*줘|해\\s*줘|해\\s*주세요|해라|해라고|으로|로)"), " ")
        t = t.replace(Regex("(?:아니|그거|이거|이걸|그걸|좀|제발|파일|문서|최소|적어도|이상|정도|대한|관련)"), " ")
        t = t.replace(Regex("(?:^|\\s)(?:줘|주세요|요|해)(?=\\s|$)"), " ").replace(Regex("\\s+"), " ").trim().trim('.', ',', '!', '?', '~', '·', '-')
        return if (t.length < 2) "NOX 문서" else t.take(60)
    }

    /** 대화 턴 목록(오래된 순)에서 파일로 만들 직전 문서 원본을 찾는다 */
    fun findPrior(goal: String, plan: FileExportPlan, turns: List<Turn>): PriorDoc? {
        val assistant = turns.filter { !it.fromUser }
        // 1) 직전 대화/리서치 결과를 가리키는 요청이면 가장 최근의 충분히 긴 답변을 그대로 쓴다
        val candidates = assistant.reversed().mapNotNull { turn ->
            val cleaned = clean(turn.text)
            if (cleaned.length < 80) null else {
                val (title, body) = extractTitleAndBody(cleaned)
                PriorDoc(title, body.ifBlank { cleaned })
            }
        }
        if (plan.sourceFromPrior || plan.sourceFromResearch) {
            // 리서치 결과를 언급했으면 조사·출처가 들어간 가장 최근 답변을 우선한다
            if (plan.sourceFromResearch) {
                candidates.firstOrNull { c -> Regex("출처|참고|조사|리서치|\\[\\d+]").containsMatchIn(c.body) }
                    ?.let { return it }
            }
            candidates.firstOrNull()?.let { return it }
        }
        // 2) 후속 문장이 아니어도 주제가 이어지면(요청 키워드가 직전 답변에 있으면) 그 내용을 바탕으로 쓴다
        val goalTerms = terms(goal)
        if (goalTerms.isNotEmpty()) {
            candidates.firstOrNull { c -> goalTerms.count { it in c.body.lowercase() } >= minOf(2, goalTerms.size) }?.let { return it }
        }
        return null
    }

    /** 최근 대화를 생성 프롬프트에 넣을 맥락 블록으로 만든다 (최대 [maxChars] 자) */
    fun contextBlock(turns: List<Turn>, maxChars: Int = 6_000): String {
        if (turns.isEmpty()) return ""
        val sb = StringBuilder()
        val recent = turns.takeLast(8)
        for (turn in recent) {
            val cleaned = clean(turn.text)
            if (cleaned.isBlank()) continue
            val speaker = if (turn.fromUser) "사용자" else "NOX"
            sb.append("$speaker: ").append(cleaned.replace(Regex("\\s+"), " ").take(900)).append('\n')
        }
        var out = sb.toString().trim()
        if (out.length > maxChars) out = out.takeLast(maxChars)
        return out
    }

    /** 문맥 검증용 핵심어 (2글자 이상 · 불용어 제외 · 소문자) */
    fun terms(text: String): Set<String> {
        val out = LinkedHashSet<String>()
        val cleaned = text.lowercase().replace(Regex("(?<![a-z])[a-z]{1,2}(?![a-z])"), " ")
        for (tok in cleaned.split(Regex("[^\\p{L}\\p{N}]+"))) {
            val w = tok.trim()
            if (w.length < 2) continue
            if (w in stopWords) continue
            if (w.all { it.isDigit() }) continue
            out.add(w)
        }
        return out
    }

    /**
     * 생성된 본문이 맥락(직전 내용·요청)과 얼마나 겹치는지 0~1.
     *  - 직전 문서가 없으면 요청 핵심어 겹침 비율
     *  - 직전 문서가 있으면 (직전 핵심어 + 요청 핵심어) 중 본문에 들어 있는 비율
     */
    fun relevance(content: String, goal: String, priorBody: String = ""): Float {
        val contentTerms = terms(content)
        if (contentTerms.isEmpty()) return 0f
        val goalTerms = terms(goal)
        val priorTerms = if (priorBody.isBlank()) emptySet() else terms(priorBody).take(40).toSet()
        val want = LinkedHashSet<String>().apply {
            addAll(priorTerms)
            addAll(goalTerms)
        }
        if (want.isEmpty()) return if (contentTerms.size >= 8) 1f else 0f
        val hit = want.count { w -> w in contentTerms || content.lowercase().contains(w) }
        return hit.toFloat() / want.size
    }

    /** 직전 맥락이 있는데도 생성 결과가 너무 엉뚱하면(겹침이 낮으면) true */
    fun isOffTopic(content: String, goal: String, priorBody: String, threshold: Float = 0.12f): Boolean {
        val text = content.trim()
        if (text.length < 200) return true
        if (priorBody.isBlank()) return relevance(text, goal) < threshold && terms(goal).size >= 2
        return relevance(text, goal, priorBody) < threshold
    }

    /** "PDF 만드는 법/가이드" 같은 엉뚱한 가이드 글로 새는지 검사 (직전 맥락이 있는데 생성 결과가 사용법 안내 위주) */
    fun looksLikePdfGuide(content: String): Boolean {
        val c = content.lowercase()
        val guideWords = listOf("ilovepdf", "smallpdf", "adobe acrobat", "pdf24", "how to", "만드는 법", "변환 사이트", "병합 방법", "압축 방법", "무료 사이트")
        return guideWords.count { c.contains(it) } >= 2
    }

    /** 목표 형식·장수에 맞는 안전한 파일 이름 (확장자 제외) */
    fun safeFileStem(title: String, plan: FileExportPlan): String {
        val base = title.trim().replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), "_").trim('.', ' ').take(50)
        val stem = base.takeIf { it.length >= 2 && it != "NOX 문서" } ?: plan.defaultStem()
        return if (plan.wantPages != null) "${stem}_${plan.wantPages}장" else stem
    }

    /** DOCX/TXT 저장용이 아닌 간단한 HTML 문서 (md 풍 본문을 제목·문단·글머리로 옮긴다) */
    fun toHtml(title: String, body: String): String {
        val sb = StringBuilder()
        sb.append("<!doctype html><html lang=\"ko\"><head><meta charset=\"utf-8\">")
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
        sb.append("<title>").append(escHtml(title)).append("</title>")
        sb.append("<style>body{font-family:'Malgun Gothic','Noto Sans KR',sans-serif;max-width:820px;margin:32px auto;padding:0 20px;line-height:1.75;color:#1f2937}")
        sb.append("h1,h2,h3{color:#111827;line-height:1.35;margin:1.2em 0 .5em}h1{border-bottom:1px solid #cbd5e1;padding-bottom:.3em}")
        sb.append("blockquote{margin:.8em 0;padding:.4em 1em;border-left:4px solid #94a3b8;color:#475569;background:#f8fafc}")
        sb.append("table{border-collapse:collapse;width:100%;margin:.8em 0}td,th{border:1px solid #cbd5e1;padding:6px 8px;font-size:.95em}th{background:#f1f5f9}")
        sb.append("hr{border:none;border-top:1px solid #cbd5e1;margin:1.2em 0}pre{background:#f8fafc;padding:10px;border-radius:8px;overflow:auto;font-size:.9em}")
        sb.append("</style></head><body>\n")
        if (title.isNotBlank()) sb.append("<h1>").append(escHtml(title)).append("</h1>\n")
        val lines = body.replace("\r\n", "\n").split('\n')
        var i = 0
        var inUl = false
        fun closeUl() { if (inUl) { sb.append("</ul>\n"); inUl = false } }
        while (i < lines.size) {
            val ln = lines[i].trim()
            when {
                ln.isEmpty() -> closeUl()
                ln.startsWith("```") -> {
                    closeUl()
                    sb.append("<pre>")
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("```")) { sb.append(escHtml(lines[i])).append('\n'); i++ }
                    sb.append("</pre>\n")
                }
                ln.startsWith("### ") -> { closeUl(); sb.append("<h3>").append(inlineHtml(ln.removePrefix("### "))).append("</h3>\n") }
                ln.startsWith("## ") -> { closeUl(); sb.append("<h2>").append(inlineHtml(ln.removePrefix("## "))).append("</h2>\n") }
                ln.startsWith("# ") -> { closeUl(); sb.append("<h1>").append(inlineHtml(ln.removePrefix("# "))).append("</h1>\n") }
                ln.startsWith(">") -> { closeUl(); sb.append("<blockquote>").append(inlineHtml(ln.trimStart('>').trim())).append("</blockquote>\n") }
                Regex("^([-*_])\\1{2,}$").matches(ln) -> { closeUl(); sb.append("<hr>\n") }
                Regex("^[-*•+]\\s+").containsMatchIn(ln) -> {
                    if (!inUl) { sb.append("<ul>\n"); inUl = true }
                    sb.append("<li>").append(inlineHtml(ln.replaceFirst(Regex("^[-*•+]\\s+"), ""))).append("</li>\n")
                }
                ln.startsWith("|") && i + 1 < lines.size && lines[i + 1].trim().let { t -> t.isNotEmpty() && t.all { it == '|' || it == '-' || it == ':' || it == ' ' } } -> {
                    closeUl()
                    val rows = ArrayList<List<String>>()
                    rows.add(PdfLayout.splitTableRow(ln))
                    i += 2
                    while (i < lines.size && lines[i].trim().startsWith("|")) { rows.add(PdfLayout.splitTableRow(lines[i].trim())); i++ }
                    sb.append("<table>")
                    rows.forEachIndexed { ri, row -> sb.append("<tr>").append(row.joinToString("") { c -> "<${if (ri == 0) "th" else "td"}>" + inlineHtml(c) + "</${if (ri == 0) "th" else "td"}>" }).append("</tr>") }
                    sb.append("</table>\n")
                    continue
                }
                else -> { closeUl(); sb.append("<p>").append(inlineHtml(ln)).append("</p>\n") }
            }
            i++
        }
        closeUl()
        sb.append("</body></html>\n")
        return sb.toString()
    }

    private fun inlineHtml(s: String): String = escHtml(PdfLayout.stripInline(s))

    private fun escHtml(s: String): String = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
