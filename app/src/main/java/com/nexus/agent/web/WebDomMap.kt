package com.nexus.agent.web

import org.json.JSONArray

/**
 * 1.0.86 — 숨겨진 백그라운드 WebView 의 **DOM 인터랙티브 맵** 한 칸.
 *  클릭 가능한 링크·버튼·입력창·선택창에 번호(id)를 붙여 AI 가 [id] 로 정확히 지목하게 한다.
 */
data class WebNode(
    val id: Int,
    val role: String,
    val tag: String,
    val text: String,
    val value: String = "",
    val placeholder: String = "",
    val href: String = "",
    val x: Int = 0,
    val y: Int = 0,
)

/**
 * 1.0.86 — 백그라운드 웹 자동화 작업 루프의 순수 로직 (Android 의존성 없음 · 단위 테스트 대상).
 *
 *  - 숨은 WebView 가 돌려준 인터랙티브 요소 JSON 을 [WebNode] 목록으로 파싱한다.
 *  - 요소 목록을 AI 가 읽는 `[0] 버튼 "로그인"` 형태의 번호 맵으로 그린다.
 *  - 페이지 변화 감지용 서명([signature])으로 See → Act → Verify 루프의 검증을 돕는다.
 *  - 최대 스텝 수 [MAX_STEPS] = 15.
 */
object WebDomMap {
    /** 1.0.86 — 한 작업에서 뒤에서 자동으로 돌 수 있는 최대 스텝 (See → Act → Verify) */
    const val MAX_STEPS = 15
    /** 한 번에 AI 에 보여 주는 인터랙티브 요소 최대 수 */
    const val MAX_NODES = 60
    /** 오프스크린 스크린샷(Vision)을 첨부하는 최대 스텝 수 — 토큰·속도 절약 */
    const val MAX_VISION_STEPS = 4
    /** DOM 맵에서 읽을 라벨 최대 길이 */
    const val LABEL_MAX = 80

    fun parse(json: String): List<WebNode> {
        if (json.isBlank()) return emptyList()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        val out = ArrayList<WebNode>(minOf(arr.length(), MAX_NODES))
        for (i in 0 until minOf(arr.length(), MAX_NODES)) {
            val o = arr.optJSONObject(i) ?: continue
            val text = o.optString("text").replace(Regex("\\s+"), " ").trim().take(LABEL_MAX)
            out += WebNode(
                id = o.optInt("id", i),
                role = o.optString("role").ifBlank { "요소" },
                tag = o.optString("tag"),
                text = text,
                value = o.optString("value").take(60),
                placeholder = o.optString("placeholder").take(60),
                href = o.optString("href").take(140),
                x = o.optInt("x"),
                y = o.optInt("y"),
            )
        }
        return out
    }

    /** 번호 맵 문자열: `[0] 링크 "로그인" → /login` · `[3] 입력창 placeholder="검색어"` */
    fun render(nodes: List<WebNode>, max: Int = MAX_NODES): String {
        if (nodes.isEmpty()) return "(인터랙티브 요소 없음 — 스크롤하거나 web_eval{js} 로 확인)"
        return nodes.take(max).joinToString("\n") { n ->
            val sb = StringBuilder()
            sb.append('[').append(n.id).append("] ").append(n.role)
            if (n.text.isNotBlank()) sb.append(" \"").append(n.text).append('"')
            if (n.placeholder.isNotBlank()) sb.append(" placeholder=\"").append(n.placeholder).append('"')
            if (n.value.isNotBlank()) sb.append(" value=\"").append(n.value).append('"')
            if (n.href.isNotBlank()) sb.append(" → ").append(n.href)
            sb.append(" (").append(n.x).append(',').append(n.y).append(')')
            sb.toString()
        }
    }

    /** 페이지 변화 감지 서명 — URL + 제목 + 요소 번호·라벨 목록 */
    fun signature(url: String, title: String, nodes: List<WebNode>): String {
        val body = nodes.joinToString("|") { "${it.id}:${it.role}:${it.text}:${it.value}:${it.href}" }
        return (url.trim() + "#" + title.trim() + "#" + body).hashCode().toString(16) + ":" + nodes.size
    }

    /** 스텝 결과가 "페이지를 바꿨다"고 볼 수 있는 동작인지 (스크롤·대기·eval 은 구조가 그대로일 수 있음) */
    fun keepGoingWithoutChange(action: String): Boolean =
        action in setOf("web_scroll", "web_wait", "web_eval", "scroll", "wait", "eval", "web_shot", "screenshot")

    /** 같은 호스트의 페이지인지 */
    fun host(url: String): String = runCatching { java.net.URI(url.trim()).host.orEmpty().lowercase() }.getOrDefault("").removePrefix("www.")

    /** 클릭·입력 실패로 볼 관찰 문구인지 */
    fun isFailure(observation: String): Boolean {
        val o = observation.trim().uppercase()
        return o.startsWith("NOT_FOUND") || o.startsWith("ERROR") || o.startsWith("CLICK_ERROR") || o.startsWith("실패")
    }
}
