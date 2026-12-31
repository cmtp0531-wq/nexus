package com.nexus.agent.agent

/**
 * 1.0.22 — 실시간 웹 검색이 필요한 질문인지 판별하고, 출처 번호가 붙은 Perplexity식 답변을 만들 때 쓰는 순수 로직.
 * 1.0.32 — `검색`(빠른 검색, 0라운드)과 `심층리서치`(다단계 재검색 2라운드 + 6페이지 정독) 모드를 분리하고,
 *          `searchUser` 에 대화 맥락(롤링 요약 + 최근 대화)을 함께 넣는다.
 * 실제 검색·페이지 읽기는 [WebTools] 가 하고, 여기서는 프롬프트 문자열만 만든다.
 */
data class WebSource(val n: Int, val title: String, val url: String, val snippet: String = "")

object WebAnswer {

    private val searchWords = listOf(
        "검색", "찾아줘", "찾아 봐", "찾아봐", "조사", "알아봐", "알아 봐", "뉴스", "최신", "실시간",
        "웹에서", "인터넷", "기사", "출처", "날씨", "환율", "주가",
        "오늘의", "트렌드",
    )

    /** 1.0.52 — 이 말들은 최신 정보를 **묻는** 말일 때만 검색한다 ("지금 심심해" 를 검색하지 않게) */
    private val softSearchWords = listOf("현재", "지금", "요즘", "출시", "발표", "올해", "이번 주", "이번주", "이번 달", "가격", "비교", "리뷰", "순위")
    private val factAsk = Regex("누구|얼마|언제|몇|알려|어떤|어디|무슨|뭐가|나왔|인기|1위|결과|\\?")
    private val personal = Regex("기분|심심|우울|힘들|배고|졸려|나 |내가|우리|너 |네가|뭐해|뭐 해|어때\\?*$")

    private val deviceWords = listOf(
        "열어", "틀어", "눌러", "켜줘", "켜 줘", "꺼줘", "꺼 줘", "알람", "타이머", "문자", "카톡",
        "설치", "삭제", "지워", "리마인드", "캘린더", "일정 등록", "와이파이", "블루투스", "볼륨",
        "밝기", "잠금", "스크린샷", "캡처", "설정", "폰에서", "휴대폰에서", "태블릿에서", "배터리",
    )

    /** 질문이 명확히 심층 조사("비교 분석", "보고서", "자세히 조사" …)일 때 자동 감지에서 deep 으로 보낸다 */
    private val deepResearchWords = listOf(
        "비교 분석", "비교분석", "보고서", "자세히 조사", "자세히 알아봐", "자세히 알려", "심층",
        "리서치", "다각도", "교차 검증", "트렌드 분석", "시장 분석", "동향 분석", "심도 있게", "깊이 있게 조사",
    )

    /** 최신 정보·검색이 필요한 질문인가. 기기 조작 명령은 false. */
    fun needsSearch(goal: String): Boolean {
        val t = goal.lowercase().trim()
        if (t.isEmpty()) return false
        // 1.0.81 — 실제 PDF·문서 파일 생성/변환 요청("11장 pdf 만들어" · "이거 pdf로 만들어")은 웹 검색으로 새지 않는다
        if (com.nexus.agent.ai.FileExportIntent.isFileExportRequest(goal)) return false
        // 1.0.81 — "67페이지로 이동" · "30쪽으로 가" · "지금 파일 열려있는데" · "이 화면 봐봐" 는 현재 화면/문서 맥락 조작이다 (웹 검색 금지)
        if (com.nexus.agent.ai.IntentGate.isScreenContextRequest(goal)) return false
        // 1.0.102 — "아까 그 구글독스 지워" 같은 앱 이름·지시어 + 명령형 동사 요청은 웹 검색할 말이 아니라 기기 조작이다
        if (com.nexus.agent.ai.IntentGate.isAppCommand(goal)) return false
        // 1.0.80 — 잠금해제·원격 기기 조작(예: "휴대폰 잠금해제 해줘")은 절대 웹 검색으로 새지 않는다
        if (LockUnlockCommand.isUnlockCommand(t)) return false
        if (com.nexus.agent.data.RemoteRouter.isDeviceControlRequest(t)) return false
        if (deviceWords.any { t.contains(it) }) return false
        if (searchWords.any { t.contains(it) }) return true
        return softSearchWords.any { t.contains(it) } && factAsk.containsMatchIn(t) && !personal.containsMatchIn(t)
    }

    /** 1.0.32 — 질문이 명확히 심층 리서치(비교 분석·보고서·자세히 조사 …)를 요하는지 */
    fun isDeepResearchRequest(goal: String): Boolean {
        val t = goal.lowercase().trim()
        if (t.isEmpty()) return false
        return deepResearchWords.any { t.contains(it) }
    }

    /** 1.0.32 — 자동 감지 모드: 기본 "search"(빠른 검색), 명확한 심층 조사면 "deep" */
    fun autoMode(goal: String): String =
        if (isDeepResearchRequest(goal)) "deep" else "search"

    /**
     * 1.0.32 — 실제 실행 모드 결정.
     * 사용자가 `+` 시트에서 직접 고른 모드("search"/"deep")는 그대로 따르고,
     * 꺼져 있으면 질문으로 자동 감지한다("off" → autoMode).
     */
    fun effectiveMode(selected: String, goal: String): String = when (selected.trim().lowercase()) {
        "search" -> "search"
        "deep" -> "deep"
        else -> autoMode(goal)
    }

    /** 검색 결과에서 URL 도메인만 짧게 */
    fun domainOf(url: String): String = runCatching {
        java.net.URI(url).host?.removePrefix("www.").orEmpty()
    }.getOrDefault("").ifBlank { url.removePrefix("https://").removePrefix("http://").substringBefore('/').take(40) }

    /** 페이지 본문 발췌 길이 (1.0.25 — 2200자 → 5500자로 대폭 확대) */
    const val PAGE_EXCERPT_CHARS = 5500

    /** 1.0.32 — 빠른 `검색` 모드에서 상위 2~3개 페이지에서 읽는 핵심 발췌 길이와 결과 수 */
    const val QUICK_PAGE_EXCERPT_CHARS = 2500
    const val QUICK_SEARCH_LIMIT = 5
    const val QUICK_PAGE_COUNT = 3
    const val DEEP_PAGE_COUNT = 6
    const val DEEP_SEARCH_LIMIT = 10

    /** 1.0.25 — 다단계 리서치 루프: 1차 검색·본문 읽기 뒤 후속 재검색 라운드 수 (최대 2회 추가 = 총 3라운드) */
    const val MAX_FOLLOW_UP_ROUNDS = 2

    /** 1.0.32 — 모드별 후속 재검색 라운드 수: 빠른 검색은 0회, 심층리서치는 최대 2라운드 */
    fun followUpRounds(deep: Boolean): Int = if (deep) MAX_FOLLOW_UP_ROUNDS else 0

    /** 모드별 정독 페이지 수: 빠른 검색 3개, 심층리서치 6개 */
    fun pageCount(deep: Boolean): Int = if (deep) DEEP_PAGE_COUNT else QUICK_PAGE_COUNT

    /** 모드별 1차 검색 결과 수: 빠른 검색 5개, 심층리서치 10개 */
    fun searchLimit(deep: Boolean): Int = if (deep) DEEP_SEARCH_LIMIT else QUICK_SEARCH_LIMIT

    /** 모드별 페이지 발췌 길이: 빠른 검색 2500자, 심층리서치 5500자 */
    fun pageExcerptChars(deep: Boolean): Int = if (deep) PAGE_EXCERPT_CHARS else QUICK_PAGE_EXCERPT_CHARS

    /** 후속 검색어를 뽑는 보조 프롬프트의 시스템 지시 */
    fun followUpSystem(agentName: String = "NOX"): String =
        "너는 ${agentName.trim().ifEmpty { "NOX" }}의 심층 리서치 보조다. 지금까지 모은 자료에서 부족한 정보·교차 검증이 필요한 부분을 채울 후속 검색어만 뽑는다. 설명 없이 JSON 문자열 배열로만 답한다."

    /** 1차 자료를 요약해 모델에게 "후속 검색어"를 묻게 만드는 사용자 프롬프트 */
    fun followUpPrompt(goal: String, sources: List<WebSource>, pages: List<Pair<WebSource, String>>): String {
        val sb = StringBuilder()
        sb.append("사용자 조사 요청: ").append(goal.trim()).append("\n\n")
        sb.append("지금까지 모은 검색 자료:\n")
        sources.take(10).forEach { s ->
            sb.append("[").append(s.n).append("] ").append(s.title)
                .append(" — ").append(s.snippet.replace('\n', ' ').take(160)).append("\n")
        }
        if (pages.isNotEmpty()) {
            sb.append("\n읽어 낸 페이지 본문 발췌:\n")
            pages.take(4).forEach { (s, body) ->
                sb.append("[").append(s.n).append("] ").append(body.replace('\n', ' ').take(400)).append("\n")
            }
        }
        sb.append("\n이 자료만으로는 부족한 정보, 서로 어긋나 교차 검증이 필요한 주장, 빠진 수치·일정·사례·최신 변화를 채울 ")
            .append("후속 검색어 2~3개를 만들어라.\n")
        sb.append("출력 형식: 다른 말 없이 JSON 문자열 배열만. 예: [\"검색어1\", \"검색어2\"]")
        return sb.toString()
    }

    /** 모델 답에서 후속 검색어 JSON 배열을 꺼낸다. JSON 이 아니면 줄 단위로도 시도한다. */
    fun parseFollowUpQueries(text: String, max: Int = 3): List<String> {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        val start = t.indexOf('[')
        val end = t.lastIndexOf(']')
        if (start >= 0 && end > start) {
            runCatching {
                val arr = org.json.JSONArray(t.substring(start, end + 1))
                for (i in 0 until arr.length()) {
                    val q = arr.optString(i).trim()
                    if (q.length >= 2) out += q
                }
            }
        }
        if (out.isEmpty()) {
            t.lines().map { it.trim().trimStart('-', '*', '•', ' ').replace(Regex("^\\d+[.)]\\s*"), "").trim('"', '\'', ' ', ',') }
                .filter { it.length in 2..120 && !it.startsWith("{") && !it.contains("검색어") }
                .forEach { out += it }
        }
        return out.distinct().take(max.coerceAtLeast(1))
    }

    /**
     * 1.0.25 — 단답 지시("4~8문장")를 완전히 없애고, 심층·구조화된 리서치 보고서 지침으로 교체했다.
     */
    fun searchSystem(agentName: String, personality: String = ""): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        val base = """
너는 ${name}다. 지금은 실시간 웹 검색 결과와 읽어 낸 페이지 본문을 근거로 사용자 질문에 심층 리서치 보고서로 답한다.
- 반드시 아래 '검색 결과'와 '페이지 내용'에 있는 사실만 근거로 삼고, 확인되지 않은 내용은 추정이라고 밝힌다.
- 모든 핵심 주장·수치 옆에 근거 출처 번호를 [1], [2] 처럼 빠짐없이 붙인다. 출처 번호는 검색 결과 번호와 같다.

# 답변 형식 (조사·분석·비교·트렌드·정리 요청)
- 절대 단답으로 끝내지 말고 충분히 길고 체계적인 리서치 보고서로 작성한다.
- ① **핵심 요약 (결론)**: 질문에 대한 답을 먼저 3~6개 불릿으로 분명하게 제시한다.
- ② **소제목별 상세 분석·배경**: 주제별 소제목을 나눠 배경·맥락·원리·주요 흐름을 깊이 있게 설명한다.
- ③ **구체적 수치·일정·사례·비교**: 날짜·금액·통계·사례를 빠짐없이 적고, 비교가 필요한 부분은 표나 항목별로 정리한다.
- ④ **한계·주의점·시사점**: 자료의 한계, 서로 다른 주장의 차이, 주의할 점, 앞으로의 전망·시사점을 덧붙인다.
- 한국어 마크다운(## 소제목, 불릿, 필요하면 표)을 쓴다. URL 을 본문에 길게 쓰지 말고 문장 끝에 [1], [2] 만 붙인다.
- 질문이 아주 단순한 사실 확인(한 단어·한 줄)일 때만 짧게 답한다.
- 답변 맨 마지막 줄에 지금 내용에 어울리는 표정 태그 하나를 [mood:COMPLETE] 처럼 붙인다.
        """.trimIndent()
        val p = personality.trim()
        return if (p.isEmpty()) base else base + "\n\n# 말투·성격\n" + p + "\n- 위 말투는 본문 말투에만 적용하고 출처 번호·사실 규칙은 그대로 지킨다."
    }

    /**
     * 1.0.32 — 빠른 `검색` 모드 시스템 프롬프트: 심층 보고서가 아니라 핵심만 빠르게,
     * 그래도 출처 번호([1], [2])는 빠짐없이 붙이게 한다.
     */
    fun quickSystem(agentName: String, personality: String = ""): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        val base = """
너는 ${name}다. 지금은 실시간 웹 검색 결과와 상위 페이지 발췌를 근거로 사용자 질문에 빠르고 간결하게 답한다.
- 반드시 아래 '검색 결과'와 '페이지 내용'에 있는 사실만 근거로 삼고, 확인되지 않은 내용은 추정이라고 밝힌다.
- 핵심 주장·수치 옆에 근거 출처 번호를 [1], [2] 처럼 빠짐없이 붙인다. 출처 번호는 검색 결과 번호와 같다.
- 답은 3~6개 불릿 또는 짧은 문단 2~3개로, 질문에 대한 결론을 맨 먼저 제시한다.
- 불필요한 서론·반복·과장 없이 빠르게 읽히게 쓰되, 필요한 수치와 날짜는 정확히 적는다.
- URL 을 본문에 길게 쓰지 말고 문장 끝에 [1], [2] 만 붙인다.
- 질문이 아주 단순한 사실 확인이면 한두 문장으로 답한다.
- 답변 맨 마지막 줄에 지금 내용에 어울리는 표정 태그 하나를 [mood:COMPLETE] 처럼 붙인다.
        """.trimIndent()
        val p = personality.trim()
        return if (p.isEmpty()) base else base + "\n\n# 말투·성격\n" + p + "\n- 위 말투는 본문 말투에만 적용하고 출처 번호·사실 규칙은 그대로 지킨다."
    }

    /** 1.0.32 — 모든 검색 프롬프트에 롤링 요약 + 최근 대화 맥락을 넣는다 */
    private fun appendConversationContext(sb: StringBuilder, conversationContext: String) {
        val ctx = conversationContext.trim()
        if (ctx.isEmpty()) return
        sb.append("# 이전 대화 맥락 (앞 대화의 흐름·조건·인물을 이어서 답하라)\n")
            .append(ctx.take(ConversationMemory.CONTEXT_BLOCK_MAX_CHARS)).append("\n\n")
    }

    private fun appendSources(sb: StringBuilder, sources: List<WebSource>, pages: List<Pair<WebSource, String>>, pageChars: Int) {
        sb.append("# 검색 결과\n")
        if (sources.isEmpty()) sb.append("(검색 결과 없음)\n")
        sources.forEach { s ->
            sb.append("[${s.n}] ${s.title}\n    ${s.url}\n")
            if (s.snippet.isNotBlank()) sb.append("    ${s.snippet.take(400)}\n")
        }
        if (pages.isNotEmpty()) {
            sb.append("\n# 페이지 내용\n")
            pages.forEach { (s, body) ->
                sb.append("## [${s.n}] ${s.title} — ${s.url}\n").append(body.take(pageChars)).append("\n\n")
            }
        }
    }

    /**
     * 검색 결과와 페이지 발췌를 모델에 넘기는 사용자 프롬프트 (페이지 발췌 5500자).
     * 1.0.32 — [conversationContext](롤링 요약 + 최근 대화)를 반드시 함께 넘겨 검색·심층리서치 중에도 앞 대화 맥락을 잇는다.
     */
    fun searchUser(
        goal: String,
        sources: List<WebSource>,
        pages: List<Pair<WebSource, String>> = emptyList(),
        conversationContext: String = "",
    ): String {
        val sb = StringBuilder()
        appendConversationContext(sb, conversationContext)
        sb.append("# 사용자 질문\n").append(goal.trim()).append("\n\n")
        appendSources(sb, sources, pages, PAGE_EXCERPT_CHARS)
        sb.append("\n위 자료를 근거로 단답으로 끝내지 말고 ① 핵심 요약 ② 소제목별 상세 분석 ③ 구체적 수치·일정·사례·비교 ④ 한계·주의점·시사점을 갖춘 심층 리서치 보고서를 써라. 핵심 주장·수치마다 [1], [2] 출처 번호를 붙여라.")
        return sb.toString()
    }

    /** 1.0.32 — 빠른 `검색` 모드 사용자 프롬프트 (상위 2~3개 페이지 핵심만 2500자 발췌 + 대화 맥락) */
    fun quickUser(
        goal: String,
        sources: List<WebSource>,
        pages: List<Pair<WebSource, String>> = emptyList(),
        conversationContext: String = "",
    ): String {
        val sb = StringBuilder()
        appendConversationContext(sb, conversationContext)
        sb.append("# 사용자 질문\n").append(goal.trim()).append("\n\n")
        appendSources(sb, sources, pages, QUICK_PAGE_EXCERPT_CHARS)
        sb.append("\n위 자료를 근거로 핵심만 빠르게 답하라. 3~6개 불릿 또는 짧은 문단으로 결론부터 정리하고 핵심 주장·수치마다 [1], [2] 출처 번호를 붙여라. 자료에 없는 내용은 추측하지 마라.")
        return sb.toString()
    }
}
