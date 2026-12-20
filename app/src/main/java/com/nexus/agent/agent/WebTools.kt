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
    // 1.0.27 — 네이버 검색 키(저장 키 이름은 1.0.25 와 동일). 발급처가 NAVER API HUB(console.ncloud.com)로 바뀌었다.
    const val KEY_NAVER_ID = "key_naver_client_id"
    const val KEY_NAVER_SECRET = "key_naver_client_secret"
    const val NAVER_HUB_BASE = "https://naverapihub.apigw.ntruss.com/search/v1"
    const val NAVER_LEGACY_BASE = "https://openapi.naver.com/v1/search"
    const val NAVER_WEB_URL = "$NAVER_HUB_BASE/webkr"
    const val NAVER_NEWS_URL = "$NAVER_HUB_BASE/news"
    const val NAVER_BLOG_URL = "$NAVER_HUB_BASE/blog"
    const val NAVER_LEGACY_WEB_URL = "$NAVER_LEGACY_BASE/webkr.json"
    const val NAVER_LEGACY_NEWS_URL = "$NAVER_LEGACY_BASE/news.json"
    const val NAVER_LEGACY_BLOG_URL = "$NAVER_LEGACY_BASE/blog.json"
    const val NAVER_KEY_URL = "https://console.ncloud.com/"
    const val NAVER_HUB_HEADER_KEY_ID = "X-NCP-APIGW-API-KEY-ID"
    const val NAVER_HUB_HEADER_KEY = "X-NCP-APIGW-API-KEY"
    const val NAVER_LEGACY_HEADER_ID = "X-Naver-Client-Id"
    const val NAVER_LEGACY_HEADER_SECRET = "X-Naver-Client-Secret"
    /** 네이버 클라우드 콘솔에서 NAVER API HUB 키를 받는 경로 */
    const val NAVER_KEY_GUIDE = "console.ncloud.com → 메뉴 → All Services → Application Services → NAVER API HUB → Application 등록 → 인증 정보에서 Client ID / Client Secret 확인"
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

    // ─────────── 1.0.27 — 네이버 검색 API: NAVER API HUB 기본 + 구 개발자센터(openapi.naver.com) 401/403 자동 폴백 ───────────
    // 2026-07-31 이후 새로 발급되는 키는 NAVER API HUB 규격
    //   GET https://naverapihub.apigw.ntruss.com/search/v1/{webkr|news|blog}?query=…&display=n&start=1[&sort=sim]&format=json
    //   헤더 X-NCP-APIGW-API-KEY-ID / X-NCP-APIGW-API-KEY
    // 을 쓰고, 401/403 이면 예전 키를 위해 openapi.naver.com/v1/search/*.json + X-Naver-Client-Id/Secret 로 1회 폴백한다.

    /** 한국어 질의인지 (한글 음절 포함) */
    fun isKorean(text: String): Boolean = text.any { it.code in 0xAC00..0xD7A3 || it.code in 0x3131..0x318E }

    /**
     * 네이버 검색 주소.
     *  - 기본(NAVER API HUB): https://naverapihub.apigw.ntruss.com/search/v1/{webkr|news|blog}?query=…&display=10&start=1[&sort=sim]&format=json
     *  - [legacy]=true(구 개발자센터): https://openapi.naver.com/v1/search/{webkr|news|blog}.json?query=…&display=10&start=1
     */
    fun naverUrl(query: String, limit: Int = 10, kind: String = "webkr", legacy: Boolean = false): String {
        val k = kind.trim().lowercase().ifBlank { "webkr" }
        val q = URLEncoder.encode(query.trim(), "UTF-8")
        val n = limit.coerceIn(1, 100)
        if (legacy) return "$NAVER_LEGACY_BASE/$k.json?query=$q&display=$n&start=1"
        val sort = if (k == "news" || k == "blog") "&sort=sim" else ""
        return "$NAVER_HUB_BASE/$k?query=$q&display=$n&start=1$sort&format=json"
    }

    /** 네이버 검색 요청 헤더 (NAVER API HUB / 구 개발자센터) */
    fun naverHeaders(clientId: String, clientSecret: String, legacy: Boolean = false): Map<String, String> =
        if (legacy) mapOf(
            NAVER_LEGACY_HEADER_ID to clientId.trim(),
            NAVER_LEGACY_HEADER_SECRET to clientSecret.trim(),
            "Accept" to "application/json",
        ) else mapOf(
            NAVER_HUB_HEADER_KEY_ID to clientId.trim(),
            NAVER_HUB_HEADER_KEY to clientSecret.trim(),
            "Accept" to "application/json",
        )

    /** NAVER API HUB 가 인증 실패(401/403)를 돌려주면 구 개발자센터 규격으로 폴백한다. */
    fun naverShouldFallback(status: Int): Boolean = status == 401 || status == 403

    /** fetch 결과(HTTP 코드 + 본문) — 네이버 검색 폴백 로직을 통신 없이 검증할 수 있게 분리한다. */
    data class NaverHttpResponse(val code: Int, val body: String)

    /** 네이버 검색 HTTP 오류(코드·본문 보관) */
    class NaverHttpException(val code: Int, val body: String) : IllegalStateException("Naver HTTP $code: ${body.take(160)}")

    /** 네이버 검색 1회 호출 결과. [legacy]=true 면 구 개발자센터 규격으로 응답받았다는 뜻. */
    data class NaverCall(val hits: List<Hit>, val legacy: Boolean)

    /** 네이버 응답 파싱: items[].title/link/description (HTML 태그·엔티티 제거) */
    fun parseNaver(json: String, limit: Int = 10): List<Hit> {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptyList()
        val arr = o.optJSONArray("items") ?: return emptyList()
        val out = mutableListOf<Hit>()
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val link = r.optString("link").trim().ifBlank { r.optString("originallink").trim() }
            if (!link.startsWith("http")) continue
            val title = clean(r.optString("title")).ifBlank { link }
            val desc = clean(r.optString("description"))
            out += Hit(title, link, desc)
        }
        return out.distinctBy { it.url }.take(limit)
    }

    /**
     * 1.0.27 — 네이버 검색 1회 호출(HTTP fetcher 주입). NAVER API HUB 로 먼저 보내고,
     * 401/403 이면 구 개발자센터 규격으로 한 번 더 보낸다. [legacyOnly]=true 면 처음부터 구 규격만 쓴다
     * (웹문서에서 이미 폴백된 뒤 뉴스·블로그도 같은 규격으로 부를 때).
     */
    suspend fun naverCallWith(
        query: String, limit: Int, kind: String, clientId: String, clientSecret: String,
        legacyOnly: Boolean = false,
        fetch: suspend (url: String, headers: Map<String, String>) -> NaverHttpResponse,
    ): NaverCall {
        suspend fun call(legacy: Boolean): NaverHttpResponse {
            val r = fetch(naverUrl(query, limit, kind, legacy), naverHeaders(clientId, clientSecret, legacy))
            if (r.code !in 200..299) throw NaverHttpException(r.code, r.body)
            return r
        }
        if (legacyOnly) return NaverCall(parseNaver(call(true).body, limit), legacy = true)
        val hub = runCatching { call(false) }.getOrElse { e ->
            if (e is NaverHttpException && naverShouldFallback(e.code)) null else throw e
        }
        if (hub != null) return NaverCall(parseNaver(hub.body, limit), legacy = false)
        return NaverCall(parseNaver(call(true).body, limit), legacy = true)
    }

    private suspend fun naver(http: OkHttpClient, clientId: String, clientSecret: String, query: String, limit: Int): List<Hit> {
        val fetcher: suspend (String, Map<String, String>) -> NaverHttpResponse = { url, headers ->
            val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.get().build()
            http.newCall(req).await().use { r -> NaverHttpResponse(r.code, r.body?.string().orEmpty()) }
        }
        val web = naverCallWith(query, limit, "webkr", clientId, clientSecret, fetch = fetcher)
        // 한국어 최신 주제면 뉴스·블로그도 조금 섞어 최신성을 보강한다 (구 규격으로 폴백됐으면 뉴스·블로그도 구 규격)
        val extra = if (isKorean(query)) {
            listOf("news" to 4, "blog" to 3).flatMap { (kind, n) ->
                runCatching { naverCallWith(query, n, kind, clientId, clientSecret, legacyOnly = web.legacy, fetch = fetcher).hits }
                    .getOrDefault(emptyList())
            }
        } else emptyList()
        return (web.hits + extra).distinctBy { it.url }.take(limit)
    }

    /**
     * 1.0.25 — 검색 우선순위.
     *  - 한국어 질의 + 네이버 키: 네이버(웹문서 + 뉴스)를 먼저 쓰고, 결과가 부족하면 Tavily → Serper → SerpApi → Brave 로 보강·폴백
     *  - 그 외: Tavily → Serper → SerpApi → Brave → 네이버 → DuckDuckGo/Bing/Wikipedia 폴백
     * 키가 여러 개면 앞순위부터 쓰고, 호출이 실패하거나 결과가 부족하면 다음 단계로 넘어가며 중복 URL 은 합친다.
     */
    suspend fun searchSmart(
        http: OkHttpClient, query: String, limit: Int = 10,
        tavilyKey: String? = null, braveKey: String? = null,
        serperKey: String? = null, serpApiKey: String? = null,
        naverId: String? = null, naverSecret: String? = null,
    ): SearchBundle {
        val naverOn = !naverId.isNullOrBlank() && !naverSecret.isNullOrBlank()
        val merged = LinkedHashMap<String, Hit>()
        val raw = mutableMapOf<String, String>()
        var engine = ""

        suspend fun run(name: String, block: suspend () -> List<Hit>): Boolean {
            val hits = runCatching { block() }.getOrNull().orEmpty()
            if (hits.isEmpty()) return false
            if (engine.isEmpty()) engine = name
            hits.forEach { merged.putIfAbsent(it.url, it) }
            return true
        }

        val naverBlock: suspend () -> List<Hit> = { naver(http, naverId!!, naverSecret!!, query, limit) }
        val tavilyBlock: suspend () -> List<Hit> = { tavily(http, tavilyKey!!, query, limit).also { raw.putAll(it.rawByUrl) }.sources }
        val serperBlock: suspend () -> List<Hit> = { serper(http, serperKey!!, query, limit) }
        val serpApiBlock: suspend () -> List<Hit> = { serpApi(http, serpApiKey!!, query, limit) }
        val braveBlock: suspend () -> List<Hit> = { brave(http, braveKey!!, query, limit) }

        val steps = mutableListOf<Pair<String, suspend () -> List<Hit>>>()
        if (isKorean(query) && naverOn) steps += "naver" to naverBlock
        if (!tavilyKey.isNullOrBlank()) steps += "tavily" to tavilyBlock
        if (!serperKey.isNullOrBlank()) steps += "serper" to serperBlock
        if (!serpApiKey.isNullOrBlank()) steps += "serpapi" to serpApiBlock
        if (!braveKey.isNullOrBlank()) steps += "brave" to braveBlock
        if (!(isKorean(query) && naverOn) && naverOn) steps += "naver" to naverBlock

        for ((name, block) in steps) {
            run(name, block)
            if (merged.size >= limit) break
        }
        if (merged.size < minOf(5, limit)) {
            run("duckduckgo") { searchHitsWide(http, query, limit) }
        }
        return SearchBundle(merged.values.take(limit), raw, engine = engine.ifEmpty { "duckduckgo" })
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
