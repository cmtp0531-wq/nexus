package com.nexus.agent.agent

/**
 * 1.0.22 — 실시간 웹 검색이 필요한 질문인지 판별하고, 출처 번호가 붙은 Perplexity식 답변을 만들 때 쓰는 순수 로직.
 * 실제 검색·페이지 읽기는 [WebTools] 가 하고, 여기서는 프롬프트 문자열만 만든다.
 */
data class WebSource(val n: Int, val title: String, val url: String, val snippet: String = "")

object WebAnswer {

    private val searchWords = listOf(
        "검색", "찾아줘", "찾아 봐", "찾아봐", "조사", "알아봐", "알아 봐", "뉴스", "최신", "실시간",
        "웹에서", "인터넷", "기사", "출처", "날씨", "환율", "주가", "순위", "가격", "비교", "리뷰",
        "현재", "오늘의", "지금", "요즘", "트렌드", "출시", "발표",
    )

    private val deviceWords = listOf(
        "열어", "틀어", "눌러", "켜줘", "켜 줘", "꺼줘", "꺼 줘", "알람", "타이머", "문자", "카톡",
        "설치", "삭제", "지워", "리마인드", "캘린더", "일정 등록", "와이파이", "블루투스", "볼륨",
        "밝기", "잠금", "스크린샷", "캡처", "설정", "폰에서", "휴대폰에서", "태블릿에서", "배터리",
    )

    /** 최신 정보·검색이 필요한 질문인가. 기기 조작 명령은 false. */
    fun needsSearch(goal: String): Boolean {
        val t = goal.lowercase().trim()
        if (t.isEmpty()) return false
        if (deviceWords.any { t.contains(it) }) return false
        return searchWords.any { t.contains(it) }
    }

    /** 검색 결과에서 URL 도메인만 짧게 */
    fun domainOf(url: String): String = runCatching {
        java.net.URI(url).host?.removePrefix("www.").orEmpty()
    }.getOrDefault("").ifBlank { url.removePrefix("https://").removePrefix("http://").substringBefore('/').take(40) }

    /** Perplexity 식 출처 번호 답변을 유도하는 시스템 프롬프트 */
    fun searchSystem(agentName: String, personality: String = ""): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        val base = """
너는 ${name}다. 지금은 실시간 웹 검색 결과를 근거로 사용자 질문에 답한다.
- 반드시 아래 '검색 결과'와 '페이지 내용'에 있는 사실만 근거로 삼는다.
- 핵심 문장 끝마다 근거 출처 번호를 [1], [2] 처럼 붙인다. 출처 번호는 검색 결과 번호와 같다.
- 서로 다른 출처의 내용을 짧게 종합하고, 확인되지 않은 내용은 추정이라고 밝힌다.
- 한국어로 4~8문장(또는 짧은 불릿 3~5개)으로 결론부터 정리한다. URL 을 본문에 길게 쓰지 않는다.
- 답변 맨 마지막 줄에 지금 내용에 어울리는 표정 태그 하나를 [mood:COMPLETE] 처럼 붙인다.
        """.trimIndent()
        val p = personality.trim()
        return if (p.isEmpty()) base else base + "\n\n# 말투·성격\n" + p + "\n- 위 말투는 본문 말투에만 적용하고 출처 번호·사실 규칙은 그대로 지킨다."
    }

    /** 검색 결과와 페이지 발췌를 모델에 넘기는 사용자 프롬프트 */
    fun searchUser(goal: String, sources: List<WebSource>, pages: List<Pair<WebSource, String>> = emptyList()): String {
        val sb = StringBuilder()
        sb.append("# 사용자 질문\n").append(goal.trim()).append("\n\n")
        sb.append("# 검색 결과\n")
        if (sources.isEmpty()) sb.append("(검색 결과 없음)\n")
        sources.forEach { s ->
            sb.append("[${s.n}] ${s.title}\n    ${s.url}\n")
            if (s.snippet.isNotBlank()) sb.append("    ${s.snippet.take(280)}\n")
        }
        if (pages.isNotEmpty()) {
            sb.append("\n# 페이지 내용\n")
            pages.forEach { (s, body) ->
                sb.append("## [${s.n}] ${s.title} — ${s.url}\n").append(body.take(2200)).append("\n\n")
            }
        }
        sb.append("\n위 자료를 근거로 [1], [2] 출처 번호를 붙여 답하라.")
        return sb.toString()
    }
}
