package com.nexus.agent.ai

/**
 * 1.0.81 — "실제 파일(.pdf / .docx / .txt / .html)을 만들어 달라"는 요청을 정확히 알아보는 순수 로직 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  사용자 제보(2026-12-26): `글쓰기` + `심층리서치` 가 켜진 상태에서 "아니 11장 pdf만들라고요" 라고 했는데
 *  앱이 실제 PDF 파일을 만들지 않고 "11장 PDF 생성 및 병합 가이드(iLovePDF·Smallpdf…)" 라는 웹 검색 글을 써 버렸다.
 *
 *  - "11장 pdf만들어" · "이거 pdf로 만들어" · "워드 파일로 뽑아줘" · "11장 PDF 생성해줘" → [FileExportPlan] (실제 파일 생성)
 *  - "pdf 만드는 법 알려줘" · "PDF로 변환하는 방법" · "PDF 프로그램 추천" → null (가이드·질문이므로 웹 검색·글쓰기로 가도 된다)
 *  - 장수("11장" · "11페이지" · "최소 10장 이상")를 [targetPages] / [minPages] 로 뽑는다.
 */
enum class ExportFormat(val ext: String, val label: String, val mime: String) {
    PDF("pdf", "PDF", "application/pdf"),
    DOCX("docx", "DOCX", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    TXT("txt", "TXT", "text/plain"),
    HTML("html", "HTML", "text/html"),
}

/** 파일 내보내기 요청 해석 결과 */
data class FileExportPlan(
    val format: ExportFormat,
    /** "11장 PDF" 처럼 정확한 장수를 말했을 때 (정확히 이 장수에 맞춘다) */
    val targetPages: Int? = null,
    /** "최소 10장 이상" 처럼 최소 장수만 말했을 때 */
    val minPages: Int? = null,
    /** "이거/위 내용/방금/아니 …" — 직전 대화·리서치 결과를 원본으로 쓴다 */
    val sourceFromPrior: Boolean = false,
    /** 리서치·조사 결과를 파일로 만들라는 말이 있는가 */
    val sourceFromResearch: Boolean = false,
    /** 사용자 원문 */
    val rawGoal: String = "",
) {
    /** 실제로 채워야 할 장수 (정확 지정 우선, 없으면 최소 장수) */
    val wantPages: Int? get() = targetPages ?: minPages
    val exactPages: Boolean get() = targetPages != null

    /** 저장할 기본 파일 이름 (확장자 없음) */
    fun defaultStem(): String = when {
        minPages != null || targetPages != null -> "NOX_${format.label}_${wantPages ?: 1}장"
        else -> "NOX_${format.label}"
    }
}

object FileExportIntent {

    /** 한 번에 허용하는 최대 목표 장수 (과도한 요청 방어) */
    const val MAX_PAGES = 60

    // ── 형식 낱말 (영문은 앞뒤에 다른 영문자가 붙지 않을 때만) ──
    private val pdfRe = Regex("(?i)(?<![a-z])pdf(?![a-z])|피디에프|pdf ?파일|pdf ?문서")
    private val docxRe = Regex("(?i)(?<![a-z])docx?(?![a-z])|워드\\s*(?:파일|문서)|워드로|워드 ?파일|워드 ?문서|마이크로소프트 ?워드|ms ?워드|(?<![a-z])word\\s*(?:file|doc)|워드 ?파일로")
    private val txtRe = Regex("(?i)(?<![a-z])txt(?![a-z])|텍스트 ?파일|텍스트 ?문서|텍스트로|텍스트 ?파일로")
    private val htmlRe = Regex("(?i)(?<![a-z])html?(?![a-z])|에이치티엠엘")

    /** 실제로 "만들어/뽑아/변환/저장" 을 요구하는 말 (한국어 활용형 포함) */
    private val createVerbRe = Regex(
        "(?:만들|만들어|만들라|만들라고|만들라구|만들라니까|만들어라|생성|뽑아|뽑|변환|바꿔|바꾸|저장해|저장하|저장해줘|내보내|출력|인쇄|다운로드|다운받|추출|해 ?줘|해 ?주세요|해 ?라|해 ?라고|줘|주세요)"
    )

    /** 가이드·방법 질문 ("pdf 만드는 법", "how to make pdf", "PDF 변환 방법 알려줘") */
    private val guideRe = Regex(
        "(?:만드는|생성하는|변환하는|합치는|뽑는|저장하는|인쇄하는)\\s*(?:법|방법|가이드|팁|순서|과정|꿀팁)" +
            "|how\\s*(?:to|do i|can i)\\b" +
            "|가이드" +
            "|어떻게\\s*(?:만|변환|생성|합|뽑|저장|인쇄)" +
            "|(?:방법|법|가이드|팁|어플|앱|프로그램|사이트|툴|도구)\\s*(?:알려|가르쳐|추천|뭐가|뭐|있어|있나)" +
            "|(?:추천|차이|비교)\\s*(?:해|좀|부탁)?\\s*[?？.!~]*\\s*$" +
            "|뭐가\\s*(?:좋|나아|쉬|빠|편해)"
    )

    /** 그래도 "…만들어줘/뽑아줘" 라고 분명히 시키면 가이드 낱말이 있어도 파일 생성으로 본다 */
    private val explicitImperativeRe = Regex(
        "(?:만들어|만들라|만들라고|만들라구|뽑아|생성해|변환해|바꿔|저장해|내보내|출력해|인쇄해)\\s*(?:줘|주세요|라|라고|라구|라니까|요|봐)?\\s*[.!~]*\\s*$"
    )

    /** 진짜 생성·변환 동사 ("읽어줘·요약해줘" 같은 읽기 요청과 구분한다) */
    private val strongCreateVerbRe = Regex(
        "(?:만들|만들어|만들라|만들라고|만들라구|만들어라|생성|뽑아|뽑|변환|바꿔|바꾸|저장해|저장하|내보내|출력|인쇄|다운로드|다운받|추출)"
    )
    private val readOnlyVerbRe = Regex("(?:읽어|요약해|번역해|검토해|분석해|설명해|보여 ?줘)")

    private val pageUnitRe = Regex("(\\d{1,3})\\s*(?:장|페이지|쪽|page|pages|p(?![a-z]))", RegexOption.IGNORE_CASE)
    private val minHintAfterRe = Regex("^\\s*(?:이상|넘게|넘도록|이상으로|이상은|이상짜리|정도는)")
    private val minHintBeforeRe = Regex("(?:최소|적어도|맨 ?날|무조건)\\s*$")
    private val approxHintAfterRe = Regex("^\\s*(?:정도|가량|쯤|짜리)")

    private val priorRefRe = Regex(
        "(?:이거|이 ?걸|이 ?내용|이 ?문서|이 ?자료|그거|그 ?걸|그 ?내용|그 ?문서|저거|위 ?내용|위에|위의|위 ?자료|방금|아까|이전|앞에서|앞서|지금까지|정리한|쓴 ?거|써 ?놓은|아니)"
    )
    private val researchRefRe = Regex("(?:리서치|조사 ?결과|조사한|검색 ?결과|연구 ?결과|자료 ?정리|보고서|리포트)")

    /** 형식 판별: 변환 목적어("~로" 가 붙은 형식)를 우선하고, 없으면 먼저 나온 형식 */
    fun detectFormat(goal: String): ExportFormat? {
        val low = goal.lowercase()
        // "pdf를 워드로 바꿔줘" → 워드(DOCX) 가 목적지
        val targetRe = Regex("(?i)(pdf|docx?|txt|html?|피디에프|워드|텍스트)\\s*(?:파일|문서)?\\s*(?:로|으로)")
        val target = targetRe.find(low)?.groupValues?.getOrNull(1).orEmpty()
        if (target.isNotEmpty()) {
            return when {
                target.startsWith("pdf") || target == "피디에프" -> ExportFormat.PDF
                target.startsWith("doc") || target == "워드" -> ExportFormat.DOCX
                target.startsWith("txt") || target == "텍스트" -> ExportFormat.TXT
                target.startsWith("htm") || target.startsWith("html") -> ExportFormat.HTML
                else -> null
            }
        }
        val hits = listOfNotNull(
            pdfRe.find(low)?.range?.first?.let { it to ExportFormat.PDF },
            docxRe.find(low)?.range?.first?.let { it to ExportFormat.DOCX },
            txtRe.find(low)?.range?.first?.let { it to ExportFormat.TXT },
            htmlRe.find(low)?.range?.first?.let { it to ExportFormat.HTML },
        ).sortedBy { it.first }
        return hits.firstOrNull()?.second
    }

    /** "pdf 만드는 법 알려줘" 처럼 방법·가이드를 묻는 말인가 */
    fun isGuideQuestion(goal: String): Boolean {
        val t = goal.trim().lowercase()
        if (t.isEmpty()) return false
        if (!guideRe.containsMatchIn(t)) return false
        // "만드는 법 말고 만들어줘" 처럼 끝에 분명한 명령이 있으면 가이드 질문이 아니다
        return !explicitImperativeRe.containsMatchIn(t)
    }

    /** "11장" · "11페이지" · "최소 10장 이상" → (targetPages, minPages) */
    fun parsePages(goal: String): Pair<Int?, Int?> {
        val m = pageUnitRe.find(goal) ?: return null to null
        val n = m.groupValues[1].toIntOrNull()?.takeIf { it in 1..MAX_PAGES } ?: return null to null
        val tail = goal.substring(m.range.last + 1).take(20)
        val head = goal.substring(0, m.range.first).takeLast(12)
        val isMin = minHintAfterRe.containsMatchIn(tail) || minHintBeforeRe.containsMatchIn(head)
        return if (isMin) null to n else n to null
    }

    /** "11장 이상" 처럼 최소 장수만 말했는지 (참고용) */
    fun isApproxPages(goal: String): Boolean {
        val m = pageUnitRe.find(goal) ?: return false
        return approxHintAfterRe.containsMatchIn(goal.substring(m.range.last + 1).take(12))
    }

    /**
     * 실제 파일 생성·변환 요청이면 [FileExportPlan] 을, 아니면 null.
     *  - 형식(PDF/DOCX/TXT/HTML)이 있어야 한다.
     *  - "만들어/뽑아/변환/저장/내보내" 같은 생성 동사나 "pdf로" 같은 변환 표현이 있어야 한다.
     *  - 방법·가이드 질문은 null.
     */
    fun detect(goal: String): FileExportPlan? {
        val raw = goal.trim()
        if (raw.isEmpty()) return null
        val low = raw.lowercase()
        val format = detectFormat(raw) ?: return null
        if (isGuideQuestion(raw)) return null
        val formatToRe = Regex("(" + Regex.escape(raw) + ")", RegexOption.IGNORE_CASE)
        val hasToConversion = when (format) {
            ExportFormat.PDF -> Regex("(?i)(?:pdf|피디에프)\\s*(?:파일|문서)?\\s*(?:로|으로)").containsMatchIn(low)
            ExportFormat.DOCX -> Regex("(?i)(?:docx?|워드|word)\\s*(?:파일|문서)?\\s*(?:로|으로)").containsMatchIn(low)
            ExportFormat.TXT -> Regex("(?i)(?:txt|텍스트)\\s*(?:파일|문서)?\\s*(?:로|으로)").containsMatchIn(low)
            ExportFormat.HTML -> Regex("(?i)(?:html?|에이치티엠엘)\\s*(?:파일|문서)?\\s*(?:로|으로)").containsMatchIn(low)
        }
        val hasStrongVerb = strongCreateVerbRe.containsMatchIn(low)
        val hasVerb = createVerbRe.containsMatchIn(low)
        // "이 PDF 요약해줘/읽어줘" 같은 읽기 요청은 파일 생성이 아니다 ("읽어서 pdf로 만들어" 같은 결합은 강한 동사로 살아난다)
        if (readOnlyVerbRe.containsMatchIn(low) && !hasStrongVerb && !hasToConversion) return null
        if (!hasStrongVerb && !hasToConversion) return null
        // "이거 pdf로" 처럼 동사 없이 변환 표현만 있는 아주 짧은 후속 문장도 허용
        if (!hasStrongVerb && !(hasToConversion && (hasVerb || raw.length <= 40))) return null
        // 도구·앱 추천 문맥 차단 ("pdf로 바꿔주는 앱 추천")
        if (Regex("(?:앱|어플|프로그램|사이트|툴|서비스)\\s*(?:추천|뭐|있어|소개)").containsMatchIn(low)) return null

        val (target, min) = parsePages(raw)
        val prior = priorRefRe.containsMatchIn(low)
        val research = researchRefRe.containsMatchIn(low)
        // "리서치 결과를 pdf로" 처럼 리서치를 언급하면 직전 내용도 원본으로 본다
        return FileExportPlan(
            format = format,
            targetPages = target,
            minPages = min,
            sourceFromPrior = prior || research || looksLikeBareFileRequest(raw, format),
            sourceFromResearch = research,
            rawGoal = raw,
        )
    }

    /** "아니 11장 pdf만들라고요" 처럼 형식·장수·동사 말고는 내용이 없는 후속 요청 */
    private fun looksLikeBareFileRequest(raw: String, format: ExportFormat): Boolean {
        var t = raw.lowercase()
        t = t.replace(pageUnitRe, " ")
        val noise = listOf(
            "pdf", "피디에프", "docx", "doc", "워드", "word", "txt", "텍스트", "html", "htm", "에이치티엠엘",
            "파일", "문서", "만들어", "만들라", "만들라고", "만들라구", "만들어줘", "만들어", "만들", "생성해", "뽑아", "뽑", "변환해", "바꿔",
            "저장해", "내보내", "출력해", "다운로드", "해줘", "해주세요", "해라", "해라고", "이거", "그거", "이걸", "그걸", "이", "그",
            "로", "으로", "좀", "제발", "아니", "장", "페이지", "쪽", "짜리", "분량", "정도", "이상", "최소", "적어도", "a4", "A4",
        ).sortedByDescending { it.length }
        for (w in noise) t = t.replace(w, " ")
        val rest = t.filter { it.isLetterOrDigit() && !it.isWhitespace() }
        return rest.length <= 4
    }

    fun isFileExportRequest(goal: String): Boolean = detect(goal) != null

    /** 목표 장수 문자열 안내 (프롬프트용) */
    fun pagesHint(plan: FileExportPlan): String = when {
        plan.targetPages != null -> "정확히 ${plan.targetPages}장"
        plan.minPages != null -> "최소 ${plan.minPages}장 이상"
        else -> "길이 지정 없음"
    }
}
