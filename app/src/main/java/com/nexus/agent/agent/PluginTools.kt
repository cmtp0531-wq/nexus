package com.nexus.agent.agent

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.LocationManager
import android.provider.ContactsContract
import com.nexus.agent.ai.await
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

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
