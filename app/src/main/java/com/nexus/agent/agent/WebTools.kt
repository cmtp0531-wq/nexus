package com.nexus.agent.agent

import com.nexus.agent.ai.await
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder

/**
 * 직접 실행(Direct Execution)용 웹 도구.
 * 브라우저 화면을 하나하나 누르지 않고 검색 결과와 웹페이지 본문을 바로 가져와서 조사 작업을 빠르게 한다.
 */
object WebTools {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 15; SM-X820) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

    data class Hit(val title: String, val url: String, val snippet: String)

    suspend fun search(http: OkHttpClient, query: String, limit: Int = 8): String {
        val hits = runCatching { searchHits(http, query, limit) }.getOrDefault(emptyList())
        if (hits.isEmpty()) return "검색 결과를 가져오지 못했습니다. open_url 로 브라우저에서 직접 검색해 보세요."
        return hits.take(limit).mapIndexed { i, h ->
            "${i + 1}. ${h.title}\n   ${h.url}\n   ${h.snippet}"
        }.joinToString("\n")
    }

    /** 1.0.22 — 출처 카드·Perplexity식 답변에 쓰려고 검색 결과를 구조화된 목록으로 돌려준다. */
    suspend fun searchHits(http: OkHttpClient, query: String, limit: Int = 8): List<Hit> {
        val hits = runCatching { duckDuckGo(http, query) }.getOrDefault(emptyList())
            .ifEmpty { runCatching { bing(http, query) }.getOrDefault(emptyList()) }
        return hits.filter { it.url.startsWith("http") && it.title.isNotBlank() }
            .distinctBy { it.url }.take(limit)
    }

    private suspend fun get(http: OkHttpClient, url: String): Pair<String, String> {
        val req = Request.Builder().url(url)
            .header("User-Agent", UA)
            .header("Accept-Language", "ko-KR,ko;q=0.9,en;q=0.7")
            .get().build()
        http.newCall(req).await().use { r ->
            val type = r.header("Content-Type").orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}")
            return type to (r.body?.string() ?: "")
        }
    }

    private suspend fun duckDuckGo(http: OkHttpClient, q: String): List<Hit> {
        val url = "https://html.duckduckgo.com/html/".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", q).addQueryParameter("kl", "kr-kr").build().toString()
        val (_, html) = get(http, url)
        val links = Regex("<a[^>]*class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        val links2 = if (links.isNotEmpty()) links else
            Regex("<a[^>]*href=\"([^\"]+)\"[^>]*class=\"result__a\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()
        val snippets = Regex("class=\"result__snippet\"[^>]*>(.*?)</(?:a|div|td)>", RegexOption.DOT_MATCHES_ALL).findAll(html).map { it.groupValues[1] }.toList()
        return links2.mapIndexed { i, m ->
            var href = decodeEntities(m.groupValues[1])
            Regex("uddg=([^&]+)").find(href)?.let { href = URLDecoder.decode(it.groupValues[1], "UTF-8") }
            if (href.startsWith("//")) href = "https:$href"
            Hit(clean(m.groupValues[2]), href, clean(snippets.getOrNull(i).orEmpty()))
        }.filter { it.url.startsWith("http") && !it.url.contains("duckduckgo.com/y.js") }
    }

    private suspend fun bing(http: OkHttpClient, q: String): List<Hit> {
        val url = "https://www.bing.com/search".toHttpUrlOrNull()!!.newBuilder()
            .addQueryParameter("q", q).addQueryParameter("setlang", "ko").build().toString()
        val (_, html) = get(http, url)
        val blocks = html.split("<li class=\"b_algo\"").drop(1)
        return blocks.mapNotNull { b ->
            val a = Regex("<h2[^>]*>\\s*<a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).find(b) ?: return@mapNotNull null
            val p = Regex("<p[^>]*>(.*?)</p>", RegexOption.DOT_MATCHES_ALL).find(b)?.groupValues?.get(1).orEmpty()
            Hit(clean(a.groupValues[2]), decodeEntities(a.groupValues[1]), clean(p))
        }
    }

    /** 웹페이지 본문을 글자만 뽑아 돌려준다. */
    suspend fun fetch(http: OkHttpClient, url: String, maxChars: Int = 6000): String {
        val u = if (url.startsWith("http")) url else "https://$url"
        val (type, body) = get(http, u)
        if (type.contains("pdf")) return "PDF 문서입니다. 파일로 내려받은 뒤 read_file 을 쓰거나 브라우저에서 여세요."
        if (!type.contains("html") && !type.contains("text") && !type.contains("json") && type.isNotBlank()) {
            return "글이 아닌 형식($type)이라 내용을 읽을 수 없습니다."
        }
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(body)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
        val text = htmlToText(body)
        val out = if (text.length > maxChars) text.take(maxChars) + "\n…(이하 생략, 총 ${text.length}자)" else text
        return "제목: $title\n주소: $u\n\n$out"
    }

    fun htmlToText(html: String): String {
        var s = html
        listOf("script", "style", "noscript", "svg", "head", "nav", "footer", "form", "iframe", "template").forEach { tag ->
            s = s.replace(Regex("(?is)<$tag\\b.*?</$tag>"), " ")
        }
        s = s.replace(Regex("(?is)<!--.*?-->"), " ")
        s = s.replace(Regex("(?i)<br\\s*/?>"), "\n")
        s = s.replace(Regex("(?i)</(p|div|li|h[1-6]|tr|section|article|blockquote|pre|table|ul|ol)>"), "\n")
        s = s.replace(Regex("(?i)<li[^>]*>"), "\n• ")
        s = s.replace(Regex("<[^>]+>"), " ")
        s = decodeEntities(s)
        s = s.replace(Regex("[ \\t\\x0B\\f\\r\\u00A0]+"), " ")
        s = s.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        return s.replace(Regex("\n{3,}"), "\n\n")
    }

    private fun clean(s: String) = decodeEntities(s.replace(Regex("<[^>]+>"), "")).replace(Regex("\\s+"), " ").trim()

    fun decodeEntities(s: String): String {
        var r = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'").replace("&apos;", "'")
            .replace("&nbsp;", " ").replace("&middot;", "·").replace("&hellip;", "…")
        r = Regex("&#(\\d+);").replace(r) { m -> m.groupValues[1].toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value }
        r = Regex("&#x([0-9a-fA-F]+);").replace(r) { m -> m.groupValues[1].toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value }
        return r
    }
}
