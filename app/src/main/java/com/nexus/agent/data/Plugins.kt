package com.nexus.agent.data

import android.content.Context
import org.json.JSONObject

/** 플러그인 분류: 기본(키 없이 바로 작동) · 확장(키/토큰 연결 시 활성화) */
enum class PluginGroup(val label: String) {
    BUILTIN("기본 · 바로 작동"),
    EXTENDED("확장 · 키 연결 시 활성화"),
}

/**
 * 1.0.23 — 플러그인 정의.
 * 피클 기본 능력(웹검색·캘린더·알람·연락처·위치·클립보드·날씨·문서·화면조작)과
 * 최신 AI 앱의 유용한 도구(GitHub·Agnes 이미지/동영상·Gmail·웹훅)를 한 화면에서 켜고 끈다.
 * [glyph] 는 UI 에서 Glyph enum 이름으로 바꿔 모노크롬 벡터 아이콘으로 그린다.
 */
data class PluginDef(
    val id: String,
    val name: String,
    val description: String,
    val group: PluginGroup,
    val glyph: String,
    /** 이 플러그인에 필요한 SecureStore 키 이름 (없으면 키 불필요) */
    val keyName: String? = null,
    /** 키가 필수인지 (false 면 공개 조회는 키 없이도 가능) */
    val keyRequired: Boolean = keyName != null,
    val keyLabel: String = "",
    val keyHint: String = "",
    val keyUrl: String = "",
    val defaultOn: Boolean = true,
)

object PluginRegistry {
    const val KEY_AGNES = "key_agnes"
    const val KEY_GITHUB = "key_github"
    const val KEY_GMAIL = "key_gmail"
    const val KEY_WEBHOOK = "key_webhook"

    val all: List<PluginDef> = listOf(
        PluginDef(
            "web_search", "실시간 웹 검색 & 페이지 요약",
            "최신 뉴스·정보를 실제로 검색하고 페이지를 읽어 출처와 함께 요약해요.",
            PluginGroup.BUILTIN, "GLOBE",
        ),
        PluginDef(
            "weather", "실시간 날씨",
            "Open-Meteo 무료 API로 지금 날씨와 오늘·내일 예보를 알려줘요.",
            PluginGroup.BUILTIN, "SUN",
        ),
        PluginDef(
            "calendar", "기기 캘린더",
            "기기 캘린더의 일정을 조회하고 새 일정을 추가해요.",
            PluginGroup.BUILTIN, "SCHEDULE",
        ),
        PluginDef(
            "alarm", "알람 · 타이머",
            "기기 알람을 맞추고 타이머를 시작해요.",
            PluginGroup.BUILTIN, "CLOCK",
        ),
        PluginDef(
            "contacts", "연락처 · 위치 · 클립보드",
            "연락처 검색, 내 위치 확인, 클립보드 읽기를 해요.",
            PluginGroup.BUILTIN, "CONTACT",
        ),
        PluginDef(
            "docx", "문서(.docx) 생성",
            "보고서·과제를 Word 문서(.docx)로 만들어 다운로드에 저장해요.",
            PluginGroup.BUILTIN, "DOC",
        ),
        PluginDef(
            "screen_agent", "화면 조작 에이전트",
            "접근성으로 화면을 읽고 앱을 직접 조작해요.",
            PluginGroup.BUILTIN, "TOUCH",
        ),
        PluginDef(
            "github", "GitHub 조회",
            "GitHub 저장소·이슈·코드를 조회해요. 토큰을 연결하면 비공개 저장소까지 볼 수 있어요.",
            PluginGroup.BUILTIN, "GITHUB",
            keyName = KEY_GITHUB, keyRequired = false, keyLabel = "GitHub 토큰 (선택)",
            keyHint = "ghp_… 또는 github_pat_…", keyUrl = "https://github.com/settings/tokens",
        ),
        PluginDef(
            "agnes_media", "Agnes 이미지 · 동영상",
            "Agnes AI로 이미지와 4~12초 동영상을 만들어요. 채팅에서 '이미지 만들어줘'라고 말해도 돼요.",
            PluginGroup.EXTENDED, "VIDEO",
            keyName = KEY_AGNES, keyRequired = true, keyLabel = "Agnes AI API 키",
            keyHint = "Agnes AI API 키 (설정에서도 관리)",
            defaultOn = false,
        ),
        PluginDef(
            "gmail", "Gmail · 메일",
            "연결한 메일 토큰으로 받은 메일을 확인하고 요약해요.",
            PluginGroup.EXTENDED, "MAIL",
            keyName = KEY_GMAIL, keyRequired = true, keyLabel = "Gmail 앱 비밀번호 · 토큰",
            keyHint = "Gmail 앱 비밀번호 또는 OAuth 토큰",
            defaultOn = false,
        ),
        PluginDef(
            "webhook", "외부 웹훅",
            "예약·작업 결과를 정해 둔 외부 웹훅 주소로 보내요.",
            PluginGroup.EXTENDED, "LINK",
            keyName = KEY_WEBHOOK, keyRequired = true, keyLabel = "웹훅 URL",
            keyHint = "https://…",
            defaultOn = false,
        ),
    )

    fun byId(id: String): PluginDef? = all.firstOrNull { it.id == id }

    fun defaultStates(): Map<String, Boolean> = all.associate { it.id to it.defaultOn }

    fun encodeStates(map: Map<String, Boolean>): String {
        val o = JSONObject()
        all.forEach { d -> o.put(d.id, map[d.id] ?: d.defaultOn) }
        return o.toString()
    }

    /** 저장된 JSON 에서 상태를 읽는다. 저장 안 된 플러그인은 기본값으로 채운다. */
    fun decodeStates(json: String?): Map<String, Boolean> {
        val defs = defaultStates().toMutableMap()
        if (json.isNullOrBlank()) return defs
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return defs
        all.forEach { d -> if (o.has(d.id)) defs[d.id] = o.optBoolean(d.id, d.defaultOn) }
        return defs
    }

    /** 플러그인이 지금 실제로 쓸 수 있는 상태인지 (켜짐 + 필요한 키가 있음) */
    fun isUsable(d: PluginDef, states: Map<String, Boolean>, hasKey: (String) -> Boolean): Boolean {
        if (states[d.id] == false) return false
        val kn = d.keyName
        if (kn != null && d.keyRequired) return hasKey(kn)
        return true
    }
}

/** 플러그인 켜짐 상태 저장소 (SharedPreferences) */
class PluginStore(context: Context) {
    private val prefs = context.getSharedPreferences("nexus_plugins", Context.MODE_PRIVATE)
    private val _states = kotlinx.coroutines.flow.MutableStateFlow(
        PluginRegistry.decodeStates(prefs.getString("states", null))
    )
    val states: kotlinx.coroutines.flow.StateFlow<Map<String, Boolean>> = _states

    fun isEnabled(id: String): Boolean = _states.value[id] ?: (PluginRegistry.byId(id)?.defaultOn ?: false)

    fun setEnabled(id: String, on: Boolean) {
        val next = _states.value.toMutableMap()
        next[id] = on
        _states.value = next
        prefs.edit().putString("states", PluginRegistry.encodeStates(next)).apply()
    }

    fun reset() {
        val d = PluginRegistry.defaultStates()
        _states.value = d
        prefs.edit().putString("states", PluginRegistry.encodeStates(d)).apply()
    }
}

/**
 * 채팅 문장에서 어떤 플러그인이 처리할 수 있는지 판별하는 순수 로직.
 * AgentEngine 이 켜 둔 플러그인 + 키 보유 상태로 실제 실행할 플러그인을 고른다.
 */
object PluginRouter {

    private val weatherWords = listOf("날씨", "기온", "우산", "미세먼지", "강수", "더워", "추워", "맑아", "비 와", "비와", "눈 와")
    private val contactsWords = listOf("연락처", "전화번호", "번호 알려", "번호 찾", "누구 번호", "저장된 번호")
    private val locationWords = listOf("내 위치", "현재 위치", "지금 위치", "어디야", "어디 있", "내가 어디")
    private val clipboardWords = listOf("클립보드", "복사한", "복사해 둔")
    private val githubWords = listOf("github", "깃허브", "깃헙", "저장소", "레포", "repository", "repo", "이슈", "pull request", "커밋", "commit")
    private val webSearchWords = listOf("검색", "찾아줘", "찾아봐", "조사", "알아봐", "뉴스", "최신", "실시간", "웹에서", "인터넷", "기사", "순위", "비교")
    private val calendarWords = listOf("일정", "캘린더", "스케줄")
    private val alarmWords = listOf("알람", "타이머", "알려줘 시간", "몇 시에 깨워")
    private val docxWords = listOf("docx", "워드 문서", "워드로", "문서 파일", "문서로 만들어", ".docx")
    private val screenWords = listOf("열어", "틀어", "눌러", "켜줘", "켜 줘", "꺼줘", "꺼 줘", "스크롤", "재생", "앱 실행", "들어가")
    private val agnesWords = listOf("이미지 만들어", "이미지 생성", "그림 그려", "그림 만들어", "사진 만들어", "동영상 만들어", "영상 만들어", "동영상 생성", "영상 생성", "영상 만들")
    private val gmailWords = listOf("메일", "지메일", "gmail", "받은편지")
    private val webhookWords = listOf("웹훅", "webhook")

    private fun has(t: String, words: List<String>) = words.any { t.contains(it) }

    /** 문장에 해당하는 플러그인 id 들 (우선순위 순) */
    fun route(goal: String): List<String> {
        val t = goal.lowercase().trim()
        if (t.isEmpty()) return emptyList()
        val out = mutableListOf<String>()
        if (has(t, weatherWords)) out += "weather"
        if (has(t, contactsWords)) out += "contacts"
        if (has(t, locationWords)) out += "contacts"
        if (has(t, clipboardWords)) out += "contacts"
        if (has(t, githubWords)) out += "github"
        if (has(t, agnesWords)) out += "agnes_media"
        if (has(t, gmailWords)) out += "gmail"
        if (has(t, webhookWords)) out += "webhook"
        if (has(t, calendarWords)) out += "calendar"
        if (has(t, alarmWords)) out += "alarm"
        if (has(t, docxWords)) out += "docx"
        if (has(t, screenWords)) out += "screen_agent"
        if (has(t, webSearchWords)) out += "web_search"
        return out.distinct()
    }

    /** 켜져 있고 키 조건도 만족하는 플러그인만 남긴다. */
    fun activeRoute(goal: String, states: Map<String, Boolean>, hasKey: (String) -> Boolean): List<String> =
        route(goal).filter { id ->
            val d = PluginRegistry.byId(id) ?: return@filter false
            PluginRegistry.isUsable(d, states, hasKey)
        }

    /** 채팅 시스템 프롬프트에 넣는 사용 가능 플러그인 안내 */
    fun promptSection(defs: List<PluginDef>): String {
        if (defs.isEmpty()) return ""
        return "# 켜진 플러그인\n" + defs.joinToString("\n") { "- ${it.name}: ${it.description}" } +
            "\n필요한 자료(날씨·GitHub 등)는 아래 '플러그인 자료'에 실제 데이터가 들어 있으면 그것을 근거로 답한다."
    }

    /** 같은 문장에서 세부 동작(플러그인 내부 도구)을 고른다: 날씨/연락처/위치/클립보드/GitHub */
    fun toolOf(goal: String): String? {
        val t = goal.lowercase().trim()
        return when {
            has(t, weatherWords) -> "weather"
            has(t, contactsWords) -> "contacts"
            has(t, locationWords) -> "location"
            has(t, clipboardWords) -> "clipboard"
            has(t, githubWords) -> "github"
            else -> null
        }
    }
}
