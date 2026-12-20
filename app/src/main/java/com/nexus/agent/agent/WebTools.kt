package com.nexus.agent.agent

import com.nexus.agent.ai.await
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 직접 실행(Direct Execution)용 웹 도구.
 * 브라우저 화면을 하나하나 누르지 않고 검색 결과와 웹페이지 본문을 바로 가져와서 조사 작업을 빠르게 한다.
 */
object WebTools {

    private const val UA =
        "Mozilla/5.0 (Linux; Android 15; SM-X820) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"

    data class Hit(val title: String, val url: String, val snippet: String)

    /** 1.0.25 — 검색 결과 묶음: Tavily 의 raw_content 같은 사전 본문도 함께 나른다. */
    data class SearchBundle(
        val sources: List<Hit>,
        val rawByUrl: Map<String, String> = emptyMap(),
        val engine: String = "duckduckgo",
    )

    // ─────────── 1.0.25 — 검색 전용 API (Tavily · Brave) + 폴백 ───────────
    const val KEY_TAVILY = "key_tavily"
    const val KEY_SERPER = "key_serper"
    const val KEY_SERPAPI = "key_serpapi"
    const val KEY_BRAVE = "key_brave"
    const val TAVILY_URL = "https://api.tavily.com/search"
    const val SERPER_URL = "https://google.serper.dev/search"
    const val SERPAPI_URL = "https://serpapi.com/search.json"
    const val BRAVE_URL = "https://api.search.brave.com/res/v1/web/search"
    const val TAVILY_KEY_URL = "https://app.tavily.com/"
    const val SERPER_KEY_URL = "https://serper.dev/"
    const val SERPAPI_KEY_URL = "https://serpapi.com/manage-api-key"
    const val BRAVE_KEY_URL = "https://api-dashboard.search.brave.com/app/keys"

    /** Tavily Search API 요청 본문 (include_raw_content = true → 페이지 본문까지 받는다) */
    fun tavilyRequestJson(query: String, limit: Int = 10, apiKey: String? = null): String {
        val o = JSONObject()
            .put("query", query.trim())
            .put("max_results", limit.coerceIn(1, 20))
            .put("include_raw_content", true)
            .put("include_answer", false)
            .put("search_depth", "advanced")
        if (!apiKey.isNullOrBlank()) o.put("api_key", apiKey.trim())
        return o.toString()
    }

    /** Tavily 응답 파싱: results[].title/url/content/raw_content */
    fun parseTavily(json: String, limit: Int = 10): SearchBundle {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return SearchBundle(emptyList(), engine = "tavily")
        val arr = o.optJSONArray("results") ?: JSONArray()
        val hits = mutableListOf<Hit>()
        val raw = mutableMapOf<String, String>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val url = r.optString("url").trim()
            if (!url.startsWith("http")) continue
            val title = r.optString("title").trim().ifBlank { url }
            val snippet = r.optString("content").replace(Regex("\\s+"), " ").trim()
            hits += Hit(title, url, snippet)
            val rc = r.optString("raw_content").trim()
            if (rc.isNotBlank()) raw[url] = rc
        }
        return SearchBundle(hits.distinctBy { it.url }.take(limit), raw, engine = "tavily")
    }

    /** Brave Web Search API 주소 */
    fun braveUrl(query: String, limit: Int = 10): String =
        "$BRAVE_URL?q=${URLEncoder.encode(query.trim(), "UTF-8")}&count=${limit.coerceIn(1, 20)}"

    /** Brave 응답 파싱: web.results[].title/url/description */
    fun parseBrave(json: String, limit: Int = 10): List<Hit> {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptyList()
        val arr = o.optJSONObject("web")?.optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<Hit>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val url = r.optString("url").trim()
            if (!url.startsWith("http")) continue
            val title = r.optString("title").trim().ifBlank { url }
            val desc = r.optString("description")
            out += Hit(title, url, clean(desc))
        }
        return out.distinctBy { it.url }.take(limit)
    }

    private suspend fun tavily(http: OkHttpClient, key: String, query: String, limit: Int): SearchBundle {
        val body = tavilyRequestJson(query, limit, key)
        val req = Request.Builder().url(TAVILY_URL)
            .header("Authorization", "Bearer ${key.trim()}")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Tavily HTTP ${r.code}: ${text.take(160)}")
            parseTavily(text, limit)
        }
    }

    private suspend fun brave(http: OkHttpClient, key: String, query: String, limit: Int): List<Hit> {
        val req = Request.Builder().url(braveUrl(query, limit))
            .header("X-Subscription-Token", key.trim())
            .header("Accept", "application/json")
            .get().build()
        return http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Brave HTTP ${r.code}: ${text.take(160)}")
            parseBrave(text, limit)
        }
    }

    // ─────────── Serper (google.serper.dev) · SerpApi (serpapi.com) ───────────

    /** Serper 요청 본문: {"q","gl":"kr","hl":"ko","num":10} (헤더 X-API-KEY) */
    fun serperRequestJson(query: String, limit: Int = 10): String = JSONObject()
        .put("q", query.trim())
        .put("gl", "kr")
        .put("hl", "ko")
        .put("num", limit.coerceIn(1, 20))
        .toString()

    /** Serper 응답 파싱: organic[].title/link/snippet */
    fun parseSerper(json: String, limit: Int = 10): List<Hit> {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptyList()
        val arr = o.optJSONArray("organic") ?: return emptyList()
        val out = mutableListOf<Hit>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val link = r.optString("link").trim()
            if (!link.startsWith("http")) continue
            out += Hit(r.optString("title").trim().ifBlank { link }, link, r.optString("snippet").trim())
        }
        return out.distinctBy { it.url }.take(limit)
    }

    /** SerpApi 주소: GET https://serpapi.com/search.json?q=…&hl=ko&gl=kr&num=10&api_key=… */
    fun serpApiUrl(query: String, apiKey: String, limit: Int = 10): String =
        "$SERPAPI_URL?q=${URLEncoder.encode(query.trim(), "UTF-8")}&hl=ko&gl=kr&num=${limit.coerceIn(1, 20)}&api_key=${URLEncoder.encode(apiKey.trim(), "UTF-8")}"

    /** SerpApi 응답 파싱: organic_results[].title/link/snippet */
    fun parseSerpApi(json: String, limit: Int = 10): List<Hit> {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptyList()
        val arr = o.optJSONArray("organic_results") ?: return emptyList()
        val out = mutableListOf<Hit>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val link = r.optString("link").trim()
            if (!link.startsWith("http")) continue
            out += Hit(r.optString("title").trim().ifBlank { link }, link, r.optString("snippet").trim())
        }
        return out.distinctBy { it.url }.take(limit)
    }

    private suspend fun serper(http: OkHttpClient, key: String, query: String, limit: Int): List<Hit> {
        val req = Request.Builder().url(SERPER_URL)
            .header("X-API-KEY", key.trim())
            .header("Content-Type", "application/json")
            .post(serperRequestJson(query, limit).toRequestBody("application/json".toMediaType()))
            .build()
        return http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Serper HTTP ${r.code}: ${text.take(160)}")
            parseSerper(text, limit)
        }
    }

    private suspend fun serpApi(http: OkHttpClient, key: String, query: String, limit: Int): List<Hit> {
        val req = Request.Builder().url(serpApiUrl(query, key, limit)).header("Accept", "application/json").get().build()
        return http.newCall(req).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("SerpApi HTTP ${r.code}: ${text.take(160)}")
            parseSerpApi(text, limit)
        }
    }

    /**
     * 1.0.25 — 검색 우선순위: Tavily → Serper → SerpApi → Brave → 기존 DuckDuckGo/Bing/Wikipedia 폴백.
     * 키가 여러 개면 앞순위부터 쓰고, 호출이 실패하면 다음 단계로 자동 폴백한다.
     */
    suspend fun searchSmart(
        http: OkHttpClient, query: String, limit: Int = 10,
        tavilyKey: String? = null, braveKey: String? = null,
        serperKey: String? = null, serpApiKey: String? = null,
    ): SearchBundle {
        if (!tavilyKey.isNullOrBlank()) {
            runCatching { tavily(http, tavilyKey, query, limit) }.getOrNull()
                ?.takeIf { it.sources.isNotEmpty() }?.let { return it }
        }
        if (!serperKey.isNullOrBlank()) {
            runCatching { serper(http, serperKey, query, limit) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { return SearchBundle(it, engine = "serper") }
        }
        if (!serpApiKey.isNullOrBlank()) {
            runCatching { serpApi(http, serpApiKey, query, limit) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { return SearchBundle(it, engine = "serpapi") }
        }
        if (!braveKey.isNullOrBlank()) {
            runCatching { brave(http, braveKey, query, limit) }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { return SearchBundle(it, engine = "brave") }
        }
        val hits = runCatching { searchHitsWide(http, query, limit) }.getOrDefault(emptyList())
        return SearchBundle(hits, engine = "duckduckgo")
    }

    suspend fun search(http: OkHttpClient, query: String, limit: Int = 10): String {
        val hits = runCatching { searchHits(http, query, limit) }.getOrDefault(emptyList())
        if (hits.isEmpty()) return "검색 결과를 가져오지 못했습니다. open_url 로 브라우저에서 직접 검색해 보세요."
        return hits.take(limit).mapIndexed { i, h ->
            "${i + 1}. ${h.title}\n   ${h.url}\n   ${h.snippet}"
        }.joinToString("\n")
    }

    /** 1.0.22 — 출처 카드·Perplexity식 답변에 쓰려고 검색 결과를 구조화된 목록으로 돌려준다. (1.0.25 기본 10개) */
    suspend fun searchHits(http: OkHttpClient, query: String, limit: Int = 10): List<Hit> {
        val hits = runCatching { duckDuckGo(http, query) }.getOrDefault(emptyList())
            .ifEmpty { runCatching { bing(http, query) }.getOrDefault(emptyList()) }
        return hits.filter { it.url.startsWith("http") && it.title.isNotBlank() }
            .distinctBy { it.url }.take(limit)
    }

    /**
     * 1.0.25 — 근거가 빈약할 때 보조 검색어로 한 번 더 찾는다.
     * 명령 문투(“조사해줘 · 정리해 줘 · 찾아봐 …”)를 걷어 낸 핵심 키워드 질의를 만든다. 원문과 같으면 null.
     */
    fun secondaryQuery(goal: String): String? {
        val original = goal.trim()
        if (original.isEmpty()) return null
        val fillers = listOf(
            "조사해서", "조사해줘", "조사해 줘", "조사", "정리해줘", "정리해 줘", "정리해서", "정리",
            "알아봐줘", "알아봐", "알아 봐", "찾아줘", "찾아봐", "찾아 봐", "검색해줘", "검색해 줘", "검색",
            "보고서를", "보고서", "써줘", "써 줘", "해줘", "해 줘", "해주세요", "주세요", "에 대해", "대해서",
            "관련", "최신", "웹에서", "인터넷에서", "자세히", "깊게", "깊이", "비교해줘", "비교", "알려줘", "알려 줘",
        )
        var t = original
        fillers.forEach { t = t.replace(it, " ") }
        t = t.replace(Regex("[?!.,~\"'()\\[\\]]"), " ").replace(Regex("\\s+"), " ").trim()
        // 한 글자짜리 조각만 남으면 보조 질의로 쓸 수 없다
        if (t.length < 2 || t == original) return null
        return t.take(120)
    }

    /** 보조 검색어까지 합쳐 최대 [limit]개의 결과를 모은다 (중복 URL 제거). */
    suspend fun searchHitsWide(http: OkHttpClient, query: String, limit: Int = 10, minHits: Int = 5): List<Hit> {
        val first = searchHits(http, query, limit)
        if (first.size >= minHits) return first
        val second = secondaryQuery(query)?.let { q -> runCatching { searchHits(http, q, limit) }.getOrDefault(emptyList()) }.orEmpty()
        return (first + second).distinctBy { it.url }.take(limit)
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

    /**
     * 웹페이지 본문을 글자만 뽑아 돌려준다.
     * 1.0.25 — OkHttp 결과가 빈 본문·403 오류·JS 렌더링 페이지면 [webView] 폴백(백그라운드 WebView evaluateJavascript)으로 한 번 더 읽는다.
     */
    suspend fun fetch(
        http: OkHttpClient, url: String, maxChars: Int = 6000,
        webView: (suspend (String) -> String?)? = null,
    ): String {
        val u = if (url.startsWith("http")) url else "https://$url"
        var title = ""
        var text = ""
        var failure = ""
        var triedWebView = false
        try {
            val (type, body) = get(http, u)
            if (type.contains("pdf")) return "PDF 문서입니다. 파일로 내려받은 뒤 read_file 을 쓰거나 브라우저에서 여세요."
            if (type.isNotBlank() && !type.contains("html") && !type.contains("text") && !type.contains("json")) {
                failure = "글이 아닌 형식($type)"
            } else {
                title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                    .find(body)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()
                text = htmlToText(body)
                // JS 로 그리는 페이지는 HTML 원문에 본문이 거의 없다 → WebView 렌더링 폴백
                if (text.length < 200 && webView != null) {
                    triedWebView = true
                    val rendered = runCatching { webView(u) }.getOrNull()
                    if (!rendered.isNullOrBlank() && rendered.trim().length > text.length) text = rendered.trim()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = e.message.orEmpty().ifBlank { e.javaClass.simpleName }
        }
        if (text.isBlank() && webView != null && !triedWebView) {
            val rendered = runCatching { webView(u) }.getOrNull()
            if (!rendered.isNullOrBlank()) { text = rendered.trim(); failure = "" }
        }
        if (text.isBlank()) return "읽기 실패: ${failure.ifBlank { "본문을 추출하지 못했습니다" }} ($u)"
        val out = if (text.length > maxChars) text.take(maxChars) + "\n…(이하 생략, 총 ${text.length}자)" else text
        return (if (title.isNotBlank()) "제목: $title\n" else "") + "주소: $u\n\n$out"
    }

    /** WebView evaluateJavascript 가 돌려준 JSON 인코딩 문자열에서 본문만 꺼낸다 (단위 테스트 대상 순수 파서). */
    fun decodeWebViewResult(raw: String?): String {
        val r = raw?.trim().orEmpty()
        if (r.isEmpty() || r == "null" || r == "\"\"") return ""
        val v = runCatching { JSONTokener(r).nextValue() }.getOrNull()
        val decoded = if (v is String) v else r
        return decoded.replace("\\n", "\n").replace("\\t", "\t").replace("\\\"", "\"").trim()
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
