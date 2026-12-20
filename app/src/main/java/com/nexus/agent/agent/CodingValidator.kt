package com.nexus.agent.agent

/**
 * 1.0.36 — 프로덕션 코딩 파이프라인의 정적 검사기 (Android 의존성 없는 순수 로직).
 *
 * QA AI 가 비판적 검수를 하기 전에 기계적으로 잡을 수 있는 결함을 먼저 검사한다.
 *  - 코드 블록(```) 닫힘
 *  - HTML `</html>` · `<script>`/`</script>` 닫힘
 *  - 중괄호 `{}` · 소괄호 `()` · 대괄호 `[]` 균형
 *  - `TODO` / `...` 생략 자리표시자
 *  - `DOMContentLoaded`(또는 defer/module/load) 초기화
 *  - 오류 핸들링(try/catch · window.onerror)
 */
data class ValidationDefect(
    val rule: String,
    val message: String,
    val severity: String = "error",
)

data class ValidationReport(
    val defects: List<ValidationDefect>,
    val ok: Boolean,
    val summary: String,
) {
    fun toPromptText(): String =
        if (ok) "정적 검사 통과 (발견된 결함 없음)"
        else defects.joinToString("\\n") { "- [${it.rule}] ${it.message}" }
}

object CodingValidator {

    const val RULE_FENCE = "코드블록"
    const val RULE_HTML_CLOSE = "HTML닫힘"
    const val RULE_SCRIPT_CLOSE = "스크립트닫힘"
    const val RULE_BALANCE = "괄호균형"
    const val RULE_PLACEHOLDER = "생략자리표시자"
    const val RULE_DOM_READY = "DOM초기화"
    const val RULE_ERROR_HANDLING = "오류핸들링"

    /** 모델 응답 원문(코드 펜스 포함)과 추출된 코드를 함께 검사한다. */
    fun validate(raw: String, code: String = "", lang: String = "html"): ValidationReport {
        val body = code.ifBlank { CodingFlow.extractCode(raw).code }
        val defects = mutableListOf<ValidationDefect>()
        if (raw.contains("```")) defects += checkCodeFenceClosed(raw)
        defects += validateCode(body).defects
        val distinct = defects.distinctBy { it.rule to it.message }
        return ValidationReport(distinct, distinct.isEmpty(), summarize(distinct))
    }

    /** 코드 본문만 검사한다 (언어 추정 포함). */
    fun validateCode(code: String): ValidationReport {
        val c = code.trim()
        if (c.isBlank()) {
            val d = listOf(ValidationDefect(RULE_FENCE, "코드가 비어 있습니다."))
            return ValidationReport(d, false, summarize(d))
        }
        val html = isHtmlLike(c)
        val defects = mutableListOf<ValidationDefect>()
        if (html) {
            defects += checkHtmlClose(c)
            defects += checkScriptClose(c)
            defects += checkDomReady(c)
            defects += checkErrorHandling(c)
        }
        defects += checkBracketBalance(c)
        defects += checkPlaceholders(c)
        val distinct = defects.distinctBy { it.rule to it.message }
        return ValidationReport(distinct, distinct.isEmpty(), summarize(distinct))
    }

    private fun summarize(defects: List<ValidationDefect>): String =
        if (defects.isEmpty()) "정적 검사 통과" else "정적 검사 결함 ${defects.size}건: " + defects.joinToString(" / ") { it.message.take(80) }

    /** HTML 문서(또는 HTML 조각)인지 */
    fun isHtmlLike(code: String): Boolean {
        val t = code.trimStart().lowercase()
        return t.startsWith("<!doctype") || t.startsWith("<html") || t.contains("<body") || t.contains("<script") || t.contains("<div")
    }

    /** 코드 펜스가 열리고 닫혔는지 */
    fun checkCodeFenceClosed(raw: String): List<ValidationDefect> {
        val fences = Regex("```").findAll(raw).count()
        if (fences == 0) return emptyList()
        return if (fences % 2 == 0) emptyList()
        else listOf(ValidationDefect(RULE_FENCE, "코드 블록(```)이 닫히지 않았습니다."))
    }

    /** HTML 문서라면 </html> 닫힘과 <html> 시작 여부를 확인한다 */
    fun checkHtmlClose(code: String): List<ValidationDefect> {
        val lower = code.lowercase()
        if (!lower.contains("<html") && !lower.contains("<!doctype")) return emptyList()
        val out = mutableListOf<ValidationDefect>()
        if (!lower.contains("</html>")) out += ValidationDefect(RULE_HTML_CLOSE, "</html> 닫는 태그가 없습니다.")
        if (lower.contains("<body") && !lower.contains("</body>")) out += ValidationDefect(RULE_HTML_CLOSE, "</body> 닫는 태그가 없습니다.")
        return out
    }

    /** <script> 와 </script> 개수가 맞는지 */
    fun checkScriptClose(code: String): List<ValidationDefect> {
        val lower = code.lowercase()
        val opens = Regex("<script\\b").findAll(lower).count()
        val closes = Regex("</script\\s*>").findAll(lower).count()
        if (opens <= closes) return emptyList()
        return listOf(ValidationDefect(RULE_SCRIPT_CLOSE, "<script> ${opens}개 중 ${closes}개만 닫혔습니다(</script> 누락)."))
    }

    /**
     * 중괄호·소괄호·대괄호 균형 검사. 문자열(' " `)과 //, /* */ 주석 안의 괄호는 세지 않는다.
     */
    fun checkBracketBalance(code: String): List<ValidationDefect> {
        val s = stripStringsAndComments(code)
        val pairs = listOf('{' to '}', '(' to ')', '[' to ']')
        val names = mapOf('{' to "중괄호 {}", '(' to "소괄호 ()", '[' to "대괄호 []")
        val out = mutableListOf<ValidationDefect>()
        for ((open, close) in pairs) {
            val o = s.count { it == open }
            val c = s.count { it == close }
            if (o != c) out += ValidationDefect(RULE_BALANCE, "${names[open]} 불균형: 여는 괄호 ${o}개, 닫는 괄호 ${c}개.")
        }
        return out
    }

    /** 문자열·주석을 공백으로 지워 괄호 세기가 문자열 내용에 속지 않게 한다. */
    private fun stripStringsAndComments(code: String): String {
        val sb = StringBuilder(code.length)
        var i = 0
        val n = code.length
        while (i < n) {
            val ch = code[i]
            val next = if (i + 1 < n) code[i + 1] else '\u0000'
            if (ch == '/' && next == '/') {
                while (i < n && code[i] != '\n') { sb.append(' '); i++ }
            } else if (ch == '/' && next == '*') {
                sb.append(' '); sb.append(' '); i += 2
                while (i < n && !(code[i] == '*' && i + 1 < n && code[i + 1] == '/')) { sb.append(if (code[i] == '\n') '\n' else ' '); i++ }
                if (i < n) { sb.append(' '); sb.append(' '); i += 2 }
            } else if (ch == '"' || ch == '\'' || ch == '`') {
                val quote = ch
                sb.append(' '); i++
                while (i < n) {
                    val c = code[i]
                    if (c == '\\' && i + 1 < n) { sb.append(' '); sb.append(' '); i += 2; continue }
                    if (c == quote) { sb.append(' '); i++; break }
                    sb.append(if (c == '\n') '\n' else ' ')
                    i++
                }
            } else {
                sb.append(ch); i++
            }
        }
        return sb.toString()
    }

    private val placeholderPatterns = listOf(
        Regex("""//\s*TODO""", RegexOption.IGNORE_CASE) to "// TODO 주석",
        Regex("""/\*\s*TODO""", RegexOption.IGNORE_CASE) to "/* TODO */ 주석",
        Regex("""<!--\s*TODO""", RegexOption.IGNORE_CASE) to "<!-- TODO --> 주석",
        Regex("""\bTODO\s*:""", RegexOption.IGNORE_CASE) to "TODO: 표시",
        Regex("""^\s*TODO\b""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)) to "TODO 줄",
        Regex("""//\s*\.\.\.\s*$""", RegexOption.MULTILINE) to "// ... 생략 주석",
        Regex("""/\*\s*\.\.\.\s*\*/""") to "/* ... */ 생략 주석",
        Regex("""^\s*\.\.\.\s*$""", RegexOption.MULTILINE) to "... 생략 줄",
        Regex("""<\s*!--\s*\.\.\.\s*--\s*>""") to "<!-- ... --> 생략 주석",
        Regex("""(?:이하|나머지)\s*생략""") to "이하 생략 표시",
    )

    /** TODO · ... 같은 생략 자리표시자가 남아 있는지 */
    fun checkPlaceholders(code: String): List<ValidationDefect> {
        val out = mutableListOf<ValidationDefect>()
        placeholderPatterns.forEach { (re, label) ->
            if (re.containsMatchIn(code)) out += ValidationDefect(RULE_PLACEHOLDER, "생략 자리표시자 '$label' 가 남아 있습니다.")
        }
        return out
    }

    /** DOM 초기화: DOMContentLoaded · defer · type="module" · window.onload 중 하나는 있어야 한다 */
    fun checkDomReady(code: String): List<ValidationDefect> {
        val lower = code.lowercase()
        val hasScript = lower.contains("<script")
        if (!hasScript) return emptyList()
        val ready = lower.contains("domcontentloaded") || lower.contains("defer") || lower.contains("type=\"module\"") ||
            lower.contains("type='module'") || lower.contains("window.onload") || lower.contains("addeventlistener(\"load\"") ||
            lower.contains("addeventlistener('load'")
        if (ready) return emptyList()
        // <head> 안에서 DOM 준비 없이 실행되는 스크립트는 DOM 요소가 아직 없어 초기화 오류가 난다.
        // </body> 직전(문서 끝)의 스크립트는 브라우저가 DOM 파싱 뒤 실행하므로 통과시킨다.
        val script = lower.indexOf("<script")
        val headEnd = lower.indexOf("</head>")
        val bodyStart = lower.indexOf("<body")
        val inHead = headEnd > script && script >= 0 && (bodyStart < 0 || script < bodyStart)
        if (inHead) return listOf(ValidationDefect(RULE_DOM_READY, "<head> 안 스크립트가 DOMContentLoaded/defer 없이 실행됩니다."))
        return emptyList()
    }

    /** 오류 핸들링: try/catch · window.onerror · addEventListener('error') · .catch( 중 하나 */
    fun checkErrorHandling(code: String): List<ValidationDefect> {
        val lower = code.lowercase()
        if (!lower.contains("<script") && !lower.contains("function") && !lower.contains("=>")) return emptyList()
        val handled = lower.contains("try") && lower.contains("catch") || lower.contains("window.onerror") ||
            lower.contains("addeventlistener('error'") || lower.contains("addeventlistener(\"error\"") || lower.contains(".catch(")
        if (handled) return emptyList()
        return listOf(ValidationDefect(RULE_ERROR_HANDLING, "오류 핸들링(try/catch 또는 window.onerror)이 없습니다.", severity = "warn"))
    }
}
