package com.nexus.agent.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import android.provider.ContactsContract
import com.nexus.agent.ai.await
import com.nexus.agent.data.PluginDef
import com.nexus.agent.data.PluginRegistry
import com.nexus.agent.data.RepeatMode
import com.nexus.agent.data.Schedule
import com.nexus.agent.data.ScheduleMath
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 1.0.23 — 플러그인 실제 도구들.
 *  - WeatherApi: Open-Meteo 무료 API (키 불필요) — 지오코딩 + 현재/오늘·내일 예보
 *  - GitHubApi : 공개 저장소 조회(토큰 있으면 비공개까지)
 *  - DevicePlugins: 클립보드 · 연락처 · 내 위치 (기기 권한 필요)
 */
object WeatherApi {
    const val GEO_URL = "https://geocoding-api.open-meteo.com/v1/search"
    const val FORECAST_URL = "https://api.open-meteo.com/v1/forecast"

    private val codeLabels = mapOf(
        0 to "맑음", 1 to "대체로 맑음", 2 to "부분적 구름", 3 to "흐림",
        45 to "안개", 48 to "서리 안개",
        51 to "약한 이슬비", 53 to "이슬비", 55 to "짙은 이슬비", 56 to "약한 어는 이슬비", 57 to "어는 이슬비",
        61 to "약한 비", 63 to "비", 65 to "강한 비", 66 to "약한 어는 비", 67 to "어는 비",
        71 to "약한 눈", 73 to "눈", 75 to "강한 눈", 77 to "눈 알갱이",
        80 to "약한 소나기", 81 to "소나기", 82 to "강한 소나기", 85 to "약한 소나기 눈", 86 to "강한 소나기 눈",
        95 to "뇌우", 96 to "뇌우 + 약한 우박", 99 to "뇌우 + 강한 우박",
    )

    fun codeLabel(code: Int): String = codeLabels[code] ?: "날씨($code)"

    private val knownCities = listOf(
        "서울", "부산", "대구", "인천", "광주", "대전", "울산", "세종", "수원", "화성", "용인", "성남", "고양",
        "부천", "안산", "안양", "평택", "시흥", "파주", "김포", "의정부", "남양주", "완주", "전주", "군산",
        "익산", "천안", "청주", "충주", "춘천", "원주", "강릉", "속초", "제주", "서귀포", "창원", "포항",
        "김해", "진주", "목포", "여수", "순천", "구미", "안동", "경주", "도쿄", "뉴욕", "런던", "파리",
        "베이징", "상하이", "오사카", "후쿠오카", "시드니", "싱가포르",
    )

    /** 문장에서 지명을 뽑는다. 없으면 "화성시" (기본). */
    fun extractPlace(goal: String): String {
        val t = goal.replace(Regex("[.,!?~\"'()\\[\\]]"), " ")
        knownCities.firstOrNull { t.contains(it) }?.let { return it }
        Regex("([가-힣A-Za-z]{1,8}(?:시|군|구|읍|면))\\s*(?:날씨|기온|비|눈|예보|어때|알려)").find(t)?.let { return it.groupValues[1] }
        Regex("(?:에서|의)\\s*([가-힣A-Za-z]{2,10})\\s*날씨").find(t)?.let { return it.groupValues[1] }
        return "화성시"
    }

    fun geocodeUrl(place: String): String =
        "$GEO_URL?name=${URLEncoder.encode(place.trim(), "UTF-8")}&count=1&language=ko&format=json"

    fun forecastUrl(lat: Double, lon: Double): String =
        "$FORECAST_URL?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m,precipitation" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=auto&forecast_days=2"

    data class Place(val name: String, val country: String, val latitude: Double, val longitude: Double)

    fun parseGeo(json: String): Place? = runCatching {
        val r = JSONObject(json).optJSONArray("results")?.optJSONObject(0) ?: return null
        Place(
            name = r.optString("name"),
            country = r.optString("country"),
            latitude = r.optDouble("latitude"),
            longitude = r.optDouble("longitude"),
        )
    }.getOrNull()

    /** Open-Meteo 예보 JSON 을 한국어 요약 문장으로 */
    fun summarize(place: Place, json: String): String? = runCatching {
        val o = JSONObject(json)
        val cur = o.optJSONObject("current") ?: return null
        val temp = cur.optDouble("temperature_2m")
        val feels = cur.optDouble("apparent_temperature")
        val hum = cur.optInt("relative_humidity_2m")
        val wind = cur.optDouble("wind_speed_10m")
        val code = cur.optInt("weather_code")
        val precip = cur.optDouble("precipitation")
        val sb = StringBuilder()
        sb.append("${place.name}${if (place.country.isNotBlank() && place.country != "대한민국") " (${place.country})" else ""} 현재 날씨\n")
        sb.append("- 상태: ${codeLabel(code)} · 기온 ${"%.1f".format(temp)}°C (체감 ${"%.1f".format(feels)}°C)\n")
        sb.append("- 습도 ${hum}% · 바람 ${"%.1f".format(wind)}km/h · 강수 ${"%.1f".format(precip)}mm\n")
        val daily = o.optJSONObject("daily")
        if (daily != null) {
            val times = daily.optJSONArray("time")
            val codes = daily.optJSONArray("weather_code")
            val maxs = daily.optJSONArray("temperature_2m_max")
            val mins = daily.optJSONArray("temperature_2m_min")
            val pops = daily.optJSONArray("precipitation_probability_max")
            if (times != null) {
                for (i in 0 until minOf(times.length(), 2)) {
                    val label = if (i == 0) "오늘" else "내일"
                    val mx = maxs?.optDouble(i, Double.NaN) ?: Double.NaN
                    val mn = mins?.optDouble(i, Double.NaN) ?: Double.NaN
                    val c = codes?.optInt(i, -1) ?: -1
                    val pop = pops?.optInt(i, -1) ?: -1
                    sb.append("- ").append(label).append(": ")
                    if (c >= 0) sb.append(codeLabel(c)).append(" · ")
                    sb.append("최고 ${"%.1f".format(mx)}°C / 최저 ${"%.1f".format(mn)}°C")
                    if (pop >= 0) sb.append(" · 강수확률 $pop%")
                    sb.append('\n')
                }
            }
        }
        sb.toString().trim()
    }.getOrNull()

    /** 지금 날씨 조회 (지오코딩 → 예보 → 요약). 실패하면 null */
    suspend fun current(http: OkHttpClient, goal: String): String? {
        val placeName = extractPlace(goal)
        val place = fetchJson(http, geocodeUrl(placeName))?.let { parseGeo(it) } ?: return null
        val forecast = fetchJson(http, forecastUrl(place.latitude, place.longitude)) ?: return null
        return summarize(place, forecast)
    }

    internal suspend fun fetchJson(http: OkHttpClient, url: String): String? = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "NOX-Android").get().build()
        http.newCall(req).await().use { r -> if (!r.isSuccessful) null else r.body?.string() }
    }.getOrNull()
}

object GitHubApi {
    const val API = "https://api.github.com"

    fun repoOf(goal: String): String? =
        Regex("([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)").find(goal)?.groupValues?.get(1)?.trimEnd('.', ',', ')')?.takeIf { it.count { c -> c == '/' } == 1 }

    fun searchQuery(goal: String): String {
        val strip = listOf(
            "깃허브", "깃헙", "github", "에서", "저장소", "레포지토리", "레포", "repository", "repo",
            "찾아줘", "찾아봐", "검색해줘", "검색", "보여줘", "알려줘", "인기", "최신", "추천", "순위",
            "이슈", "커밋", "pull request", "pr", "commit", "issue", "목록", "좀", "해줘",
        )
        var t = goal
        strip.forEach { t = t.replace(it, " ", ignoreCase = true) }
        return t.replace(Regex("[.,!?~\"'()\\[\\]{}]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    fun repoUrl(repo: String): String = "$API/repos/$repo"

    fun searchUrl(query: String): String = "$API/search/repositories?q=${URLEncoder.encode(query, "UTF-8")}&sort=stars&order=desc&per_page=5"

    /** 저장소 하나 요약 */
    fun parseRepoSummary(json: String): String? = runCatching {
        val o = JSONObject(json)
        val full = o.optString("full_name").takeIf { it.isNotBlank() } ?: return null
        val sb = StringBuilder()
        sb.append("$full").append(if (o.optBoolean("private")) " (비공개)" else "").append('\n')
        o.optString("description").takeIf { it.isNotBlank() && it != "null" }?.let { sb.append("- 설명: $it\n") }
        sb.append("- ⭐ ${o.optInt("stargazers_count")} · 포크 ${o.optInt("forks_count")} · 이슈 ${o.optInt("open_issues_count")}")
        o.optString("language").takeIf { it.isNotBlank() && it != "null" }?.let { sb.append(" · 언어 $it") }
        sb.append('\n')
        sb.append("- 최근 푸시: ${o.optString("pushed_at").take(10)} · 기본 브랜치 ${o.optString("default_branch")}\n")
        sb.append("- 주소: ${o.optString("html_url")}")
        sb.toString()
    }.getOrNull()

    /** 저장소 검색 상위 5개 요약 */
    fun parseSearchSummary(json: String): String? = runCatching {
        val arr = JSONObject(json).optJSONArray("items") ?: return null
        if (arr.length() == 0) return "검색 결과가 없어요."
        val sb = StringBuilder("GitHub 저장소 검색 결과 (인기순)\n")
        for (i in 0 until minOf(arr.length(), 5)) {
            val o = arr.optJSONObject(i) ?: continue
            sb.append("${i + 1}. ${o.optString("full_name")} · ⭐ ${o.optInt("stargazers_count")}")
            o.optString("language").takeIf { it.isNotBlank() && it != "null" }?.let { sb.append(" · $it") }
            sb.append('\n')
            o.optString("description").takeIf { it.isNotBlank() && it != "null" }?.let { sb.append("   ${it.take(140)}\n") }
            sb.append("   ${o.optString("html_url")}\n")
        }
        sb.toString().trim()
    }.getOrNull()

    /** 문장에 맞는 GitHub 조회를 실행한다. 공개 조회는 토큰 없이도 가능(시간당 60회). */
    suspend fun lookup(http: OkHttpClient, goal: String, token: String?): String? {
        val repo = repoOf(goal)
        val url = if (repo != null) repoUrl(repo) else {
            val q = searchQuery(goal)
            if (q.isBlank() || q.length < 2) return null
            searchUrl(q)
        }
        val rb = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "NOX-Android")
        token?.trim()?.takeIf { it.isNotEmpty() }?.let { rb.header("Authorization", "Bearer $it") }
        val body = runCatching {
            http.newCall(rb.get().build()).await().use { r -> if (!r.isSuccessful) null else r.body?.string() }
        }.getOrNull() ?: return null
        return if (repo != null) parseRepoSummary(body) else parseSearchSummary(body)
    }
}

/**
 * 1.0.25 — GitHub 실제 편집 도구.
 *  - github_edit : PUT /repos/{owner}/{repo}/contents/{path} — 파일 생성/수정 커밋 (기존 SHA 자동 조회)
 *  - github_issue: POST /repos/{owner}/{repo}/issues — 이슈 작성
 * 요청 빌더는 순수 JSONObject 라 단위 테스트로 검증한다.
 */
object GitHubEditApi {
    const val API = "https://api.github.com"
    private const val JSON_TYPE = "application/json; charset=utf-8"
    private const val UA = "NOX-Android"

    fun encodePath(path: String): String =
        path.trim().trimStart('/').split('/').filter { it.isNotEmpty() }
            .joinToString("/") { seg -> URLEncoder.encode(seg, "UTF-8").replace("+", "%20") }

    fun repoOf(text: String): String? = GitHubApi.repoOf(text)

    fun contentsUrl(repo: String, path: String): String =
        "$API/repos/${repo.trim()}/contents/${encodePath(path)}"

    fun putContentsUrl(repo: String, path: String): String = contentsUrl(repo, path)

    /** PUT /contents/{path} 본문 — content 는 Base64(줄바꿈 없음), 기존 파일 수정이면 sha 포함 */
    fun putContentsJson(message: String, contentBase64: String, sha: String? = null, branch: String? = null): String {
        val o = JSONObject()
            .put("message", message.trim().ifBlank { "NOX: update file" })
            .put("content", contentBase64.trim())
        sha?.trim()?.takeIf { it.isNotEmpty() }?.let { o.put("sha", it) }
        branch?.trim()?.takeIf { it.isNotEmpty() }?.let { o.put("branch", it) }
        return o.toString()
    }

    fun issueUrl(repo: String): String = "$API/repos/${repo.trim()}/issues"

    fun issueJson(title: String, body: String, labels: List<String> = emptyList(), assignees: List<String> = emptyList()): String {
        val o = JSONObject().put("title", title.trim().take(256)).put("body", body.trim())
        if (labels.isNotEmpty()) {
            val a = JSONArray(); labels.map { it.trim() }.filter { it.isNotEmpty() }.forEach { a.put(it) }
            o.put("labels", a)
        }
        if (assignees.isNotEmpty()) {
            val a = JSONArray(); assignees.map { it.trim() }.filter { it.isNotEmpty() }.forEach { a.put(it) }
            o.put("assignees", a)
        }
        return o.toString()
    }

    private fun auth(token: String) = token.trim()

    /** 기존 파일의 blob SHA 조회 (없는 파일이면 null → 새 파일 생성) */
    suspend fun getFileSha(http: OkHttpClient, token: String, repo: String, path: String, branch: String? = null): String? {
        val url = contentsUrl(repo, path) + (branch?.trim()?.takeIf { it.isNotEmpty() }?.let { "?ref=" + URLEncoder.encode(it, "UTF-8") } ?: "")
        val rb = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json").header("User-Agent", UA)
            .header("Authorization", "Bearer ${auth(token)}")
        http.newCall(rb.get().build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (r.code == 404) return null
            if (!r.isSuccessful) throw IllegalStateException("GitHub 조회 HTTP ${r.code}: ${text.take(200)}")
            return runCatching { JSONObject(text).optString("sha").trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
    }

    /** 파일 생성/수정 커밋. 성공하면 사람이 읽는 요약 문장을 돌려준다. */
    suspend fun putFile(
        http: OkHttpClient, token: String, repo: String, path: String, content: String,
        message: String, shaIn: String? = null, branch: String? = null,
    ): String {
        if (token.isBlank()) throw IllegalStateException("GitHub 토큰이 필요합니다. 플러그인 → GitHub에서 토큰을 연결해 주세요.")
        val cleanRepo = repo.trim().trim('/')
        if (!cleanRepo.contains('/')) throw IllegalStateException("repo 는 owner/repo 형식이어야 합니다.")
        val cleanPath = path.trim().trimStart('/')
        if (cleanPath.isBlank()) throw IllegalStateException("수정할 파일 경로가 비어 있습니다.")
        val sha = shaIn?.trim()?.takeIf { it.isNotEmpty() } ?: getFileSha(http, token, cleanRepo, cleanPath, branch)
        val b64 = android.util.Base64.encodeToString(content.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val body = putContentsJson(message, b64, sha, branch)
        val rb = Request.Builder().url(putContentsUrl(cleanRepo, cleanPath))
            .header("Accept", "application/vnd.github+json").header("User-Agent", UA)
            .header("Authorization", "Bearer ${auth(token)}")
            .put(body.toRequestBody(JSON_TYPE.toMediaType()))
        return http.newCall(rb.build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("GitHub 편집 HTTP ${r.code}: ${text.take(200)}")
            val o = runCatching { JSONObject(text) }.getOrNull()
            val commit = o?.optJSONObject("commit")?.optString("sha").orEmpty().take(7)
            val html = o?.optJSONObject("content")?.optString("html_url").orEmpty()
            "GitHub 파일 ${if (sha == null) "생성" else "수정"} 완료: $cleanRepo/$cleanPath (커밋 ${commit.ifBlank { "?" }})" +
                (if (html.isNotBlank()) " · $html" else "")
        }
    }

    /** 이슈 작성. 성공하면 번호와 주소를 돌려준다. */
    suspend fun createIssue(
        http: OkHttpClient, token: String, repo: String, title: String, body: String,
        labels: List<String> = emptyList(),
    ): String {
        if (token.isBlank()) throw IllegalStateException("GitHub 토큰이 필요합니다. 플러그인 → GitHub에서 토큰을 연결해 주세요.")
        val cleanRepo = repo.trim().trim('/')
        if (title.isBlank()) throw IllegalStateException("이슈 제목이 비어 있습니다.")
        val payload = issueJson(title, body, labels)
        val rb = Request.Builder().url(issueUrl(cleanRepo))
            .header("Accept", "application/vnd.github+json").header("User-Agent", UA)
            .header("Authorization", "Bearer ${auth(token)}")
            .post(payload.toRequestBody(JSON_TYPE.toMediaType()))
        return http.newCall(rb.build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("GitHub 이슈 HTTP ${r.code}: ${text.take(200)}")
            val o = runCatching { JSONObject(text) }.getOrNull()
            "GitHub 이슈 작성 완료 #${o?.optInt("number") ?: 0}: ${title.trim()} · ${o?.optString("html_url").orEmpty()}"
        }
    }
}

/**
 * 1.0.25 — Notion 실제 편집 도구 (Notion API 2022-06-28).
 *  - notion_search : POST /v1/search — 페이지·DB 검색
 *  - notion_read   : GET /v1/pages/{id} + GET /v1/blocks/{id}/children — 페이지 제목·본문 읽기
 *  - notion_append : PATCH /v1/blocks/{id}/children — 새 글·블록 추가
 */
object NotionApi {
    const val BASE = "https://api.notion.com/v1"
    const val VERSION = "2022-06-28"
    const val SEARCH_URL = "$BASE/search"
    private const val JSON_TYPE = "application/json; charset=utf-8"

    fun searchUrl(): String = SEARCH_URL

    fun searchJson(query: String, filter: String? = null, pageSize: Int = 10): String {
        val o = JSONObject().put("query", query.trim()).put("page_size", pageSize.coerceIn(1, 100))
        when (filter?.trim()?.lowercase()) {
            "page" -> o.put("filter", JSONObject().put("property", "object").put("value", "page"))
            "database", "db" -> o.put("filter", JSONObject().put("property", "object").put("value", "database"))
        }
        return o.toString()
    }

    /** Notion id 정리: URL 이나 하이픈 포함 id 에서 32자리(하이픈 제거)를 뽑는다 */
    fun id(raw: String): String {
        // URL 안 제목 끝 글자가 16진수(e, a …)여도 마지막 32자리를 취해 정확한 id 를 뽑는다
        Regex("[0-9a-fA-F]{32,}").findAll(raw.replace("-", "")).lastOrNull()?.let { return it.value.takeLast(32) }
        val tail = raw.trim().substringAfterLast('/').substringBefore('?').substringBefore('#')
        return tail.replace("-", "")
    }

    fun pageUrl(pageId: String): String = "$BASE/pages/${id(pageId)}"

    fun blocksUrl(blockId: String, pageSize: Int = 100): String =
        "$BASE/blocks/${id(blockId)}/children?page_size=${pageSize.coerceIn(1, 100)}"

    fun appendUrl(blockId: String): String = "$BASE/blocks/${id(blockId)}/children"

    fun appendTextJson(text: String): String = appendBlocksJson(text)

    /** 글을 Notion 블록 JSON(children)으로 바꾼다. 줄 앞 #/##/###/-/> 로 제목·목록·인용을 만든다. */
    fun appendBlocksJson(text: String): String {
        val children = JSONArray()
        val lines = text.trim().lines().map { it.trimEnd() }.filter { it.isNotBlank() }.take(100)
        fun block(type: String, content: String) {
            val rt = JSONArray().put(
                JSONObject().put("type", "text")
                    .put("text", JSONObject().put("content", content.trim().take(2000)))
            )
            children.put(JSONObject().put("object", "block").put("type", type).put(type, JSONObject().put("rich_text", rt)))
        }
        lines.forEach { raw ->
            val t = raw.trimStart()
            when {
                t.startsWith("### ") -> block("heading_3", t.removePrefix("### "))
                t.startsWith("## ") -> block("heading_2", t.removePrefix("## "))
                t.startsWith("# ") -> block("heading_1", t.removePrefix("# "))
                t.startsWith("- ") || t.startsWith("* ") -> block("bulleted_list_item", t.drop(2))
                t.startsWith("> ") -> block("quote", t.drop(2))
                else -> block("paragraph", t)
            }
        }
        if (children.length() == 0) block("paragraph", text)
        return JSONObject().put("children", children).toString()
    }

    private fun richText(arr: JSONArray?): String {
        if (arr == null) return ""
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            sb.append(o.optString("plain_text").ifBlank { o.optJSONObject("text")?.optString("content").orEmpty() })
        }
        return sb.toString()
    }

    private fun titleOf(o: JSONObject): String {
        o.optJSONArray("title")?.let { return richText(it) }
        val props = o.optJSONObject("properties") ?: return ""
        val keys = props.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val p = props.optJSONObject(k) ?: continue
            val t = p.optJSONArray("title") ?: continue
            val s = richText(t)
            if (s.isNotBlank()) return s
        }
        return ""
    }

    /** 검색 결과를 사람이 읽는 목록으로 */
    fun parseSearchResults(json: String): String {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return "노션 응답을 해석할 수 없어요"
        val arr = o.optJSONArray("results") ?: JSONArray()
        if (arr.length() == 0) return "노션 검색 결과가 없어요. (Integration 에 페이지·DB 가 연결돼 있는지 확인해 주세요)"
        val sb = StringBuilder("노션 검색 결과 (${arr.length()}개)\n")
        for (i in 0 until arr.length()) {
            val r = arr.optJSONObject(i) ?: continue
            val obj = r.optString("object", "page")
            val title = titleOf(r).ifBlank { "(제목 없음)" }
            val url = r.optString("url").trim()
            sb.append("${i + 1}. [${if (obj == "database") "DB" else "페이지"}] $title\n")
            sb.append("   id: ${r.optString("id")}\n")
            if (url.isNotBlank()) sb.append("   $url\n")
        }
        return sb.toString().trim()
    }

    /** 블록 children 응답에서 글자만 뽑는다 */
    fun parseBlocksText(json: String): String {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return ""
        val arr = o.optJSONArray("results") ?: return ""
        val lines = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            val type = b.optString("type")
            val body = b.optJSONObject(type) ?: continue
            val text = richText(body.optJSONArray("rich_text"))
            if (text.isBlank()) continue
            lines += when (type) {
                "heading_1" -> "# $text"
                "heading_2" -> "## $text"
                "heading_3" -> "### $text"
                "bulleted_list_item" -> "- $text"
                "numbered_list_item" -> "1. $text"
                "quote" -> "> $text"
                "code" -> "```\n$text\n```"
                else -> text
            }
        }
        return lines.joinToString("\n")
    }

    fun parsePageTitle(json: String): String {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return ""
        return titleOf(o)
    }

    private fun headers(token: String, rb: Request.Builder): Request.Builder = rb
        .header("Authorization", "Bearer ${token.trim()}")
        .header("Notion-Version", VERSION)
        .header("Content-Type", "application/json")

    private fun requireToken(token: String) {
        if (token.isBlank()) throw IllegalStateException("Notion 토큰이 필요합니다. 플러그인 → Notion에서 토큰을 연결해 주세요.")
    }

    suspend fun search(http: OkHttpClient, token: String, query: String, filter: String? = null): String {
        requireToken(token)
        val rb = headers(token, Request.Builder().url(searchUrl()))
            .post(searchJson(query, filter).toRequestBody(JSON_TYPE.toMediaType()))
        return http.newCall(rb.build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Notion HTTP ${r.code}: ${text.take(200)}")
            parseSearchResults(text)
        }
    }

    suspend fun readPage(http: OkHttpClient, token: String, pageId: String): String {
        requireToken(token)
        val cleanId = id(pageId)
        if (cleanId.isBlank()) throw IllegalStateException("읽을 노션 페이지 id 또는 URL 이 필요합니다.")
        val pageTitle: String
        http.newCall(headers(token, Request.Builder().url(pageUrl(cleanId))).get().build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Notion 페이지 HTTP ${r.code}: ${text.take(200)}")
            pageTitle = parsePageTitle(text)
        }
        val bodyText: String
        http.newCall(headers(token, Request.Builder().url(blocksUrl(cleanId))).get().build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Notion 블록 HTTP ${r.code}: ${text.take(200)}")
            bodyText = parseBlocksText(text)
        }
        return buildString {
            append("노션 페이지: ").append(pageTitle.ifBlank { "(제목 없음)" }).append(" (").append(cleanId).append(")\n")
            append(bodyText.ifBlank { "(본문 블록이 비어 있음)" })
        }
    }

    /** page_id 또는 block_id 에 글·블록을 추가한다 (PATCH /blocks/{id}/children) */
    suspend fun append(http: OkHttpClient, token: String, blockId: String, text: String): String {
        requireToken(token)
        if (text.isBlank()) throw IllegalStateException("노션에 추가할 내용이 비어 있습니다.")
        val cleanId = id(blockId)
        if (cleanId.isBlank()) throw IllegalStateException("추가할 노션 페이지·블록 id 가 필요합니다.")
        val rb = headers(token, Request.Builder().url(appendUrl(cleanId)))
            .patch(appendBlocksJson(text).toRequestBody(JSON_TYPE.toMediaType()))
        return http.newCall(rb.build()).await().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Notion 추가 HTTP ${r.code}: ${body.take(200)}")
            val n = runCatching { JSONObject(body).optJSONArray("results")?.length() ?: 0 }.getOrDefault(0)
            "노션에 블록 ${n}개를 추가했어요 ($cleanId)."
        }
    }
}

/** 1.0.25 — Slack 연동 (Bot 토큰): 채널 조회 · 메시지 전송 */
object SlackApi {
    const val BASE = "https://slack.com/api"
    const val CHANNELS_URL = "$BASE/conversations.list?types=public_channel,private_channel,im&limit=50"
    private const val JSON_TYPE = "application/json; charset=utf-8"

    fun postMessageUrl(): String = "$BASE/chat.postMessage"

    fun postMessageJson(channel: String, text: String): String =
        JSONObject().put("channel", channel.trim()).put("text", text.trim().take(3900)).toString()

    fun parseChannels(json: String): List<Pair<String, String>> {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptyList()
        if (!o.optBoolean("ok", false)) return emptyList()
        val arr = o.optJSONArray("channels") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val c = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = c.optString("id").trim()
            if (id.isBlank()) null else id to c.optString("name").ifBlank { c.optString("user") }.ifBlank { id }
        }
    }

    fun parsePostResult(json: String, channel: String): String {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return "Slack 응답을 해석할 수 없어요"
        if (!o.optBoolean("ok", false)) return "Slack 전송 실패: ${o.optString("error").ifBlank { "unknown_error" }}"
        val ts = o.optString("ts")
        return "Slack 메시지 전송 완료 (${o.optString("channel").ifBlank { channel }}${if (ts.isNotBlank()) " · ts $ts" else ""})"
    }

    private fun requireToken(token: String) {
        if (token.isBlank()) throw IllegalStateException("Slack Bot 토큰이 필요합니다. 플러그인 → Slack에서 토큰을 연결해 주세요.")
    }

    suspend fun channels(http: OkHttpClient, token: String): String {
        requireToken(token)
        val rb = Request.Builder().url(CHANNELS_URL).header("Authorization", "Bearer ${token.trim()}")
        return http.newCall(rb.get().build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Slack HTTP ${r.code}: ${text.take(200)}")
            val list = parseChannels(text)
            if (list.isEmpty()) "Slack 채널이 없거나 응답을 읽지 못했어요: ${text.take(160)}"
            else "Slack 채널 (${list.size}개)\n" + list.joinToString("\n") { (id, name) -> "- $name ($id)" }
        }
    }

    suspend fun post(http: OkHttpClient, token: String, channel: String, text: String): String {
        requireToken(token)
        if (channel.isBlank()) throw IllegalStateException("메시지를 보낼 Slack 채널(id 또는 이름)이 필요합니다.")
        if (text.isBlank()) throw IllegalStateException("보낼 메시지가 비어 있습니다.")
        val rb = Request.Builder().url(postMessageUrl())
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Content-Type", "application/json; charset=utf-8")
            .post(postMessageJson(channel, text).toRequestBody(JSON_TYPE.toMediaType()))
        return http.newCall(rb.build()).await().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Slack HTTP ${r.code}: ${body.take(200)}")
            parsePostResult(body, channel)
        }
    }
}

/** 1.0.25 — Discord (Bot 토큰): 채널에 메시지 전송 */
object DiscordApi {
    const val API = "https://discord.com/api/v10"
    private const val JSON_TYPE = "application/json; charset=utf-8"

    fun channelMessagesUrl(channelId: String): String = "$API/channels/${channelId.trim()}/messages"

    fun messageJson(content: String): String = JSONObject().put("content", content.trim().take(1900)).toString()

    fun parseSent(json: String): String {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return "Discord 응답을 해석할 수 없어요"
        val err = o.optString("message").trim()
        if (!o.has("id")) return "Discord 전송 실패: ${err.ifBlank { json.take(160) }}"
        return "Discord 메시지 전송 완료 (id ${o.optString("id")})"
    }

    suspend fun send(http: OkHttpClient, token: String, channelId: String, content: String): String {
        if (token.isBlank()) throw IllegalStateException("Discord Bot 토큰이 필요합니다. 플러그인 → Discord에서 연결해 주세요.")
        if (channelId.isBlank()) throw IllegalStateException("메시지를 보낼 Discord 채널 id 가 필요합니다.")
        if (content.isBlank()) throw IllegalStateException("보낼 메시지가 비어 있습니다.")
        val rb = Request.Builder().url(channelMessagesUrl(channelId))
            .header("Authorization", "Bot ${token.trim()}")
            .header("Content-Type", "application/json; charset=utf-8")
            .post(messageJson(content).toRequestBody(JSON_TYPE.toMediaType()))
        return http.newCall(rb.build()).await().use { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Discord HTTP ${r.code}: ${body.take(200)}")
            parseSent(body)
        }
    }
}

/** 1.0.25 — Gmail (Google OAuth 토큰): 메일 검색·요약·발송 */
object GmailApi {
    const val API = "https://gmail.googleapis.com/gmail/v1/users/me"
    private const val JSON_TYPE = "application/json; charset=utf-8"

    fun sendUrl(): String = "$API/messages/send"

    fun listUrl(query: String, max: Int = 5): String {
        val q = query.trim()
        val base = "$API/messages?maxResults=${max.coerceIn(1, 20)}"
        return if (q.isEmpty()) base else base + "&q=" + URLEncoder.encode(q, "UTF-8")
    }

    fun messageUrl(id: String): String =
        "$API/messages/${URLEncoder.encode(id.trim(), "UTF-8")}?format=metadata" +
            "&metadataHeaders=Subject&metadataHeaders=From&metadataHeaders=Date&metadataHeaders=To"

    /** RFC 2822 메일 원문을 Gmail API raw 필드용 Base64URL 문자열로 만든다 */
    fun rawMessage(to: String, subject: String, body: String): String {
        val raw = "Content-Type: text/plain; charset=UTF-8\r\n" +
            "MIME-Version: 1.0\r\n" +
            "To: ${to.trim()}\r\n" +
            "Subject: ${subject.trim()}\r\n\r\n" + body
        // 순수 JVM Base64URL — 단위 테스트에서도 동작하고 API 26+ 에서 표준이지다
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(Charsets.UTF_8))
    }

    fun sendJson(to: String, subject: String, body: String): String =
        JSONObject().put("raw", rawMessage(to, subject, body)).toString()

    fun parseSend(json: String): String {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull()
        val id = o?.optString("id").orEmpty()
        return if (id.isNotBlank()) "Gmail 전송 완료 (id $id)" else "Gmail 전송 응답을 해석할 수 없어요: ${json.take(120)}"
    }

    fun parseListIds(json: String): List<String> {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return emptyList()
        val arr = o.optJSONArray("messages") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.optString("id")?.takeIf { it.isNotBlank() } }
    }

    fun parseMessageSummary(json: String): String {
        val o = runCatching { JSONObject(json.trim()) }.getOrNull() ?: return ""
        val headers = o.optJSONObject("payload")?.optJSONArray("headers")
        var subject = ""; var from = ""; var date = ""
        if (headers != null) for (i in 0 until headers.length()) {
            val h = headers.optJSONObject(i) ?: continue
            when (h.optString("name").lowercase()) {
                "subject" -> subject = h.optString("value")
                "from" -> from = h.optString("value")
                "date" -> date = h.optString("value")
            }
        }
        val snippet = o.optString("snippet")
        return listOf(
            "제목: ${subject.ifBlank { "(제목 없음)" }}",
            if (from.isNotBlank()) "보낸 사람: $from" else "",
            if (date.isNotBlank()) "날짜: $date" else "",
            if (snippet.isNotBlank()) "미리보기: ${snippet.take(160)}" else "",
        ).filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun requireToken(token: String) {
        if (token.isBlank()) throw IllegalStateException("Gmail(Google OAuth) 토큰이 필요합니다. 플러그인 → Gmail에서 토큰을 연결해 주세요.")
    }

    suspend fun search(http: OkHttpClient, token: String, query: String, max: Int = 5): String {
        requireToken(token)
        val rb = Request.Builder().url(listUrl(query, max)).header("Authorization", "Bearer ${token.trim()}")
        val ids = http.newCall(rb.get().build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Gmail HTTP ${r.code}: ${text.take(200)}")
            parseListIds(text)
        }
        if (ids.isEmpty()) return "Gmail 검색 결과가 없어요"
        val sb = StringBuilder("Gmail 검색 결과 (${ids.size}개)\n")
        ids.take(max).forEachIndexed { i, id ->
            val summary = runCatching {
                http.newCall(Request.Builder().url(messageUrl(id)).header("Authorization", "Bearer ${token.trim()}").get().build()).await().use { r ->
                    if (!r.isSuccessful) "" else parseMessageSummary(r.body?.string().orEmpty())
                }
            }.getOrDefault("")
            sb.append("${i + 1}. $id · ${summary.ifBlank { "(내용 없음)" }}\n")
        }
        return sb.toString().trim()
    }

    suspend fun send(http: OkHttpClient, token: String, to: String, subject: String, body: String): String {
        requireToken(token)
        if (to.isBlank()) throw IllegalStateException("받는 사람(to) 주소가 필요합니다.")
        val rb = Request.Builder().url(sendUrl())
            .header("Authorization", "Bearer ${token.trim()}")
            .header("Content-Type", "application/json; charset=utf-8")
            .post(sendJson(to, subject, body).toRequestBody(JSON_TYPE.toMediaType()))
        return http.newCall(rb.build()).await().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException("Gmail HTTP ${r.code}: ${text.take(200)}")
            parseSend(text)
        }
    }
}

/**
 * 1.0.25 — 앱·웹 직접 조작형 외부 서비스 열기.
 * PluginDef 의 appPackage 가 설치돼 있으면 앱을 먼저 열고, 없으면 공식 웹(url)을 연다.
 * 그 뒤 에이전트가 화면 [번호]를 읽고 접근성 조작으로 직접 편집·실행한다.
 */
object ServiceLauncher {
    fun resolve(query: String): PluginDef? = PluginRegistry.findConnector(query)

    fun isInstalled(ctx: Context, pkg: String): Boolean =
        pkg.isNotBlank() && runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess

    /** 앱이 설치돼 있으면 앱을 먼저 열고, 없으면 공식 웹(url)을 연다. [urlOverride] 가 있으면 항상 그 주소를 연다. */
    fun open(ctx: Context, def: PluginDef, urlOverride: String = ""): Pair<Boolean, String> {
        if (urlOverride.isBlank() && def.appPackage.isNotBlank() && isInstalled(ctx, def.appPackage)) {
            val launch = ctx.packageManager.getLaunchIntentForPackage(def.appPackage)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                if (runCatching { ctx.startActivity(launch) }.isSuccess) {
                    return true to "${def.name} 앱(${def.appName.ifBlank { def.name }})을 열었습니다"
                }
            }
        }
        val url = urlOverride.trim().ifBlank { def.url }
        if (url.isBlank()) return false to "${def.name} 앱이 설치돼 있지 않고 공식 웹 주소도 없습니다"
        val (ok, _) = DeviceTools.openUrl(ctx, url)
        return ok to "${def.name} 웹($url)을 열었습니다"
    }
}

/**
 * 1.0.24 — 채팅 안 예약 능력.
 * 사용자가 자연어로 예약을 요청하면 AI가 create_schedule / list_schedules / delete_schedule 도구를 불러
 * ScheduleStore + ScheduleAlarm 에 실제로 등록·조회·취소한다. 여기에는 그 판단에 쓰는 순수 로직만 둔다.
 */
object ScheduleTools {

    val TOOL_NAMES = setOf("create_schedule", "list_schedules", "delete_schedule")

    /** 도구 인자에서 정리한 예약 한 건의 명세 */
    data class Spec(
        val title: String,
        val prompt: String,
        val hour: Int,
        val minute: Int,
        val repeat: RepeatMode,
        val dayOffset: Int = 0,
    )

    private val nativeHours = listOf(
        "열한" to "11", "열두" to "12", "다섯" to "5", "여섯" to "6", "일곱" to "7", "여덟" to "8",
        "아홉" to "9", "한" to "1", "두" to "2", "세" to "3", "네" to "4", "열" to "10",
    )
    private val pmWords = listOf("오후", "저녁", "밤", "늦은")
    private val amWords = listOf("오전", "새벽", "아침", "이른")

    /** "매일 밤 9시 반" · "오전 7시 30분" · "21:30" 에서 (시, 분)을 읽는다. 실패하면 null. */
    fun parseTime(text: String): Pair<Int, Int>? {
        var t = text
        // 한글 수 시각(한 시·두 시·열한 시…)을 숫자로 바꿔 둔다 ("세 시간" 같은 말은 건너뛴다)
        Regex("(열한|열두|다섯|여섯|일곱|여덟|아홉|한|두|세|네|열)\\s*시(?!\\s*간)").find(t)?.let { m ->
            nativeHours.firstOrNull { it.first == m.groupValues[1] }?.let { (_, num) ->
                t = t.replaceRange(m.range, "${num}시")
            }
        }
        Regex("(?<!\\d)(\\d{1,2})\\s*:\\s*(\\d{2})(?!\\d)").find(t)?.let { m ->
            val h = m.groupValues[1].toIntOrNull() ?: return@let
            val mi = m.groupValues[2].toIntOrNull() ?: return@let
            if (h in 0..23 && mi in 0..59) return h to mi
        }
        Regex("(오전|오후|새벽|아침|낮|저녁|밤|늦은|이른)?\\s*(\\d{1,2})\\s*시(?:\\s*(반|\\d{1,2})\\s*분?)?").find(t)?.let { m ->
            var h = m.groupValues[2].toIntOrNull() ?: return@let
            val mark = m.groupValues[1]
            val minRaw = m.groupValues[3]
            val mi = when {
                minRaw == "반" -> 30
                minRaw.isNotBlank() -> minRaw.toIntOrNull() ?: return@let
                else -> 0
            }
            if (h !in 0..23 || mi !in 0..59) return@let
            if (mark in pmWords && h in 1..11) h += 12
            else if (mark in amWords && h == 12) h = 0
            else if (mark == "밤" && h == 12) h = 0 // 밤 12시 = 자정
            return h to mi
        }
        return null
    }

    /** 반복 방식 추론: 평일·주말·매일, 없으면 한 번 */
    fun repeatOf(text: String): RepeatMode {
        val t = text.lowercase()
        return when {
            listOf("평일", "주중", "월~금", "월-금", "weekday").any { t.contains(it) } -> RepeatMode.WEEKDAYS
            listOf("주말", "weekend").any { t.contains(it) } -> RepeatMode.WEEKENDS
            listOf("매일", "맨날", "날마다", "daily", "every day", "everyday").any { t.contains(it) } -> RepeatMode.DAILY
            else -> RepeatMode.ONCE
        }
    }

    /** 모델이 넘긴 repeat 값 해석 (once/daily/weekdays/weekends · 한글) */
    fun parseRepeat(raw: String): RepeatMode? {
        val r = raw.trim().lowercase()
        if (r.isEmpty()) return null
        return when {
            r in listOf("once", "one", "single", "1", "한 번", "한번", "오늘", "내일", "모레") -> RepeatMode.ONCE
            r in listOf("daily", "day", "everyday", "every day", "매일", "맨날", "날마다") -> RepeatMode.DAILY
            r in listOf("weekdays", "weekday", "평일", "주중", "평일마다") -> RepeatMode.WEEKDAYS
            r in listOf("weekends", "weekend", "주말", "주말마다") -> RepeatMode.WEEKENDS
            else -> repeatOf(r).takeIf { it != RepeatMode.ONCE }
        }
    }

    /** "내일"·"모레" 같은 첫 실행 날짜 이동 (오늘/없음 = 0) */
    fun dayOffsetOf(text: String): Int {
        val t = text.lowercase()
        return when {
            t.contains("모레") || t.contains("dayafter") || t.contains("day after tomorrow") -> 2
            t.contains("내일") || t.contains("명일") || t.contains("tomorrow") -> 1
            else -> 0
        }
    }

    /** dayOffset 만큼 뒤의 hour:minute 시각(ms). 오늘/과거면 null. */
    fun firstRunAt(hour: Int, minute: Int, dayOffset: Int, now: Long, tz: TimeZone = TimeZone.getDefault()): Long? {
        if (dayOffset <= 0) return null
        val c = Calendar.getInstance(tz).apply {
            timeInMillis = now
            add(Calendar.DAY_OF_MONTH, dayOffset)
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return c.timeInMillis.takeIf { it > now }
    }

    /** 예약 제목을 요청 문장에서 만든다: "매일 밤 9시 반에 영단어 테스트 해줘" → "영단어 테스트" */
    fun deriveTitle(prompt: String): String {
        var t = prompt.trim().lineSequence().firstOrNull().orEmpty()
        t = t.replace(Regex("(오전|오후|새벽|아침|낮|저녁|밤|늦은|이른)?\\s*\\d{1,2}\\s*시(\\s*(반|\\d{1,2})\\s*분?)?"), " ")
        t = t.replace(Regex("\\d{1,2}\\s*:\\s*\\d{2}"), " ")
        val strip = listOf(
            "매일매일", "매일", "맨날", "날마다", "평일마다", "평일", "주중", "주말마다", "주말",
            "오늘", "내일", "모레", "아침", "점심", "저녁", "밤", "새벽", "오전", "오후", "낮",
            "마다", "반복해서", "한 번", "한번", "에", "에는", "좀", "해줘", "해 줘",
            "알려줘", "알려 줘", "보여줘", "보여 줘", "보내줘", "보내 줘", "실행해줘", "체크해줘",
        )
        strip.forEach { t = t.replace(it, " ") }
        t = t.replace(Regex("[.,!?~\"'()\\[\\]]"), " ").replace(Regex("\\s+"), " ").trim()
        return t.take(24).trim().ifBlank { "예약" }
    }

    /** 모델이 부른 create_schedule 인자를 정리한다. 시각을 알 수 없으면 null. */
    fun specFromArgs(args: JSONObject, goal: String, now: Long): Spec? {
        fun str(vararg keys: String): String = keys.firstNotNullOfOrNull { k ->
            args.optString(k).takeIf { it.isNotBlank() && it != "null" }
        }.orEmpty().trim()
        fun intOf(vararg keys: String): Int? = keys.firstNotNullOfOrNull { k ->
            if (args.has(k)) args.optString(k).trim().toDoubleOrNull()?.toInt() else null
        }
        val prompt = str("prompt", "task", "command", "text", "goal", "request").ifBlank { goal.trim() }.take(2000)
        val timeHint = str("time", "when")
        var hour = intOf("hour", "h")
        var minute = intOf("minute", "min", "m")
        if (hour == null || hour !in 0..23) {
            val parsed = parseTime(timeHint) ?: parseTime(prompt) ?: parseTime(goal) ?: return null
            hour = parsed.first; minute = parsed.second
        } else if (minute == null || minute !in 0..59) {
            val parsed = parseTime(timeHint) ?: parseTime(prompt) ?: parseTime(goal)
            minute = if (parsed != null && parsed.first == hour) parsed.second else 0
        }
        val repeat = parseRepeat(str("repeat", "repeat_mode", "mode", "repeatType")) ?: repeatOf(prompt + " " + goal)
        val dayOffset = dayOffsetOf(str("date", "day", "when") + " " + timeHint + " " + prompt + " " + goal)
        val title = str("title", "name", "label").ifBlank { deriveTitle(prompt) }
        return Spec(title.take(40), prompt, hour, minute, repeat, dayOffset)
    }

    /** 예약 한 건을 사람이 읽는 한 줄로 */
    fun describe(s: Schedule, now: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): String {
        val state = if (s.enabled) "켜짐" else "꺼짐"
        val next = if (s.enabled) ScheduleMath.nextRunLabel(s.nextRunAt, s.repeat, now, tz) else "꺼짐"
        return "#${s.id} · ${s.title} · ${ScheduleMath.timeText(s)} · ${s.repeat.label} · $state · 다음: $next"
    }

    /** 목록 전체를 답변용 텍스트로 */
    fun listText(items: List<Schedule>, now: Long = System.currentTimeMillis(), tz: TimeZone = TimeZone.getDefault()): String {
        if (items.isEmpty()) return "등록된 예약이 없어요. 예: \"매일 밤 9시 반에 영단어 테스트 해줘\""
        return items.sortedByDescending { it.createdAt }.joinToString("\n") { s ->
            describe(s, now, tz) + " · 내용: ${s.prompt.replace('\n', ' ').take(60)}"
        }
    }

    /** 취소 대상 예약 찾기: id 우선, 없으면 제목·내용 일치, "아까/방금" 같은 말이면 가장 최근 예약 */
    fun matchForDelete(items: List<Schedule>, id: Long?, query: String): Schedule? {
        if (id != null) return items.firstOrNull { it.id == id }
        val q = query.trim().lowercase()
        if (q.isNotEmpty()) {
            items.firstOrNull { it.title.lowercase() == q }?.let { return it }
            items.firstOrNull { it.title.lowercase().contains(q) || it.prompt.lowercase().contains(q) }?.let { return it }
            if (listOf("아까", "방금", "최근", "마지막", "그거", "그 예약", "방금 거").any { q.contains(it) }) {
                return items.maxByOrNull { it.createdAt }
            }
            return null
        }
        return items.maxByOrNull { it.createdAt }
    }

    /**
     * 이 문장이 예약(스케줄) 요청인가 — 대화 경로로 빠지지 않고 에이전트 도구로 보내기 위한 판별.
     * "예약/스케줄"이 있거나, 시각 + 반복(매일·평일·주말) 또는 시각 + 아침/내일 같은 날짜 말이 함께 있을 때 true.
     */
    fun isScheduleRequest(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val lower = t.lowercase()
        if (listOf("예약", "스케줄", "schedule").any { lower.contains(it) }) return true
        val time = parseTime(t) != null
        if (!time) return false
        val repeat = listOf("매일", "맨날", "평일", "주중", "주말", "반복").any { lower.contains(it) }
        val day = listOf("아침", "점심", "저녁", "밤", "새벽", "오전", "오후", "오늘", "내일", "모레", "낮").any { lower.contains(it) }
        val ask = listOf("알려", "보내", "해줘", "해 줘", "실행", "깨워", "알림", "리마인드", "정리", "체크", "테스트").any { lower.contains(it) }
        return (repeat && ask) || (day && ask)
    }
}

/** 기기 안 플러그인 도구: 클립보드 · 연락처 · 내 위치 */
object DevicePlugins {

    fun readClipboard(ctx: Context): String? = runCatching {
        val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        clip.getItemAt(0).coerceToText(ctx)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.take(1800)
    }.getOrNull()

    fun contactQuery(goal: String): String {
        val strip = listOf("연락처", "전화번호", "번호", "알려줘", "찾아줘", "찾아", "검색", "누구", "저장된", "에서", "에", "의", "좀", "해줘")
        var t = goal
        strip.forEach { t = t.replace(it, " ") }
        return t.replace(Regex("[.,!?~\"'()\\[\\]]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    @SuppressLint("MissingPermission")
    fun searchContacts(ctx: Context, query: String): String? {
        if (ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return "연락처 권한이 꺼져 있어요. NOX 설정 → 화면 제어 권한에서 연락처 권한을 허용해 주세요."
        }
        val q = contactQuery(query).ifBlank { return null }
        val sb = StringBuilder()
        val uri = ContactsContract.CommonDataKinds.Phone.CONTENT_URI
        val proj = arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER)
        val sel = "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        runCatching {
            ctx.contentResolver.query(uri, proj, sel, arrayOf("%$q%", "%$q%"), null)?.use { c ->
                while (c.moveToNext() && sb.lines().size < 8) {
                    val name = c.getString(0) ?: "(이름 없음)"
                    val number = c.getString(1) ?: ""
                    sb.append("- ").append(name).append(": ").append(number).append('\n')
                }
            }
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() } ?: "'$q' 에 해당하는 연락처를 찾지 못했어요."
    }

    @SuppressLint("MissingPermission")
    fun lastLocation(ctx: Context): String? {
        val fine = ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            return "위치 권한이 꺼져 있어요. NOX 설정 → 화면 제어 권한에서 위치 권한을 허용해 주세요."
        }
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return null
        val loc = runCatching {
            lm.getProviders(true).mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
                .maxByOrNull { it.time }
        }.getOrNull() ?: return "기기에 저장된 최근 위치가 없어요. 위치 서비스를 켜고 한 번 이동해 보세요."
        val addr = runCatching {
            @Suppress("DEPRECATION")
            Geocoder(ctx, Locale.KOREA).getFromLocation(loc.latitude, loc.longitude, 1)?.firstOrNull()?.getAddressLine(0)
        }.getOrNull().orEmpty()
        val ago = ((System.currentTimeMillis() - loc.time) / 60_000L).coerceAtLeast(0L)
        return "${addr.ifBlank { "위도 ${"%.4f".format(loc.latitude)}, 경도 ${"%.4f".format(loc.longitude)}" }} (약 ${ago}분 전 측정)"
    }
}
