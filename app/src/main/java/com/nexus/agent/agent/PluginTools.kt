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
import com.nexus.agent.data.RepeatMode
import com.nexus.agent.data.Schedule
import com.nexus.agent.data.ScheduleMath
import okhttp3.OkHttpClient
import okhttp3.Request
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
