package com.nexus.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.25 — 제미나이 Gem 스타일 커스텀 에이전트.
 * 에이전트마다 ① 무엇을 하는 역할인지(설명) ② 성격·지침(Instructions) ③ 참고 자료(knowledgeItems)
 * ④ 개별 권한(permissions 6종)을 따로 가진다.
 */

/** 참고 자료 한 조각: 직접 입력한 텍스트 메모 또는 기기에서 첨부한 문서·텍스트 파일 내용 */
data class GemKnowledge(
    val id: String,
    val title: String,
    val text: String,
    /** "직접 입력" 또는 첨부한 파일 이름 */
    val source: String = "직접 입력",
    val addedAt: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("text", text).put("source", source).put("addedAt", addedAt)

    companion object {
        const val MAX_TEXT = 12_000
        fun fromJson(o: JSONObject?): GemKnowledge? {
            if (o == null) return null
            val id = o.optString("id").ifBlank { "k_" + o.optLong("addedAt") }
            val text = o.optString("text").take(MAX_TEXT)
            val title = o.optString("title").trim().take(80).ifBlank { o.optString("source").ifBlank { "참고 자료" } }
            if (text.isBlank() && o.optString("source").isBlank()) return null
            return GemKnowledge(id, title, text, o.optString("source").ifBlank { "직접 입력" }, o.optLong("addedAt"))
        }
    }
}

/** 에이전트별 개별 권한 6종 */
data class GemPermissions(
    /** 웹 검색·자료 조사 */
    val webSearch: Boolean = true,
    /** 태블릿 화면·앱 조작 */
    val deviceControl: Boolean = true,
    /** 문서·파일 생성 */
    val fileCreate: Boolean = true,
    /** 예약·알람 등록 */
    val schedule: Boolean = true,
    /** 다른 기기 원격 조종 */
    val remoteControl: Boolean = true,
    /** 이미지·동영상 생성 */
    val mediaGen: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("webSearch", webSearch).put("deviceControl", deviceControl).put("fileCreate", fileCreate)
        .put("schedule", schedule).put("remoteControl", remoteControl).put("mediaGen", mediaGen)

    /** 켜진 권한의 짧은 배지 라벨 */
    fun enabledLabels(): List<String> = LABELS.filter { (key, _) -> value(key) }.map { it.second }

    /** 실제로 켜져 있는 권한 수 */
    fun enabledCount(): Int = LABELS.count { (key, _) -> value(key) }

    fun value(key: String): Boolean = when (key) {
        "webSearch" -> webSearch
        "deviceControl" -> deviceControl
        "fileCreate" -> fileCreate
        "schedule" -> schedule
        "remoteControl" -> remoteControl
        "mediaGen" -> mediaGen
        else -> false
    }

    fun with(key: String, on: Boolean): GemPermissions = when (key) {
        "webSearch" -> copy(webSearch = on)
        "deviceControl" -> copy(deviceControl = on)
        "fileCreate" -> copy(fileCreate = on)
        "schedule" -> copy(schedule = on)
        "remoteControl" -> copy(remoteControl = on)
        "mediaGen" -> copy(mediaGen = on)
        else -> this
    }

    companion object {
        val ALL_ON = GemPermissions()

        /** (키, 화면 라벨, 설명) — 화면 순서와 같은 순서 */
        val LABELS: List<Pair<String, String>> = listOf(
            "webSearch" to "웹 검색",
            "deviceControl" to "화면 조작",
            "fileCreate" to "파일 생성",
            "schedule" to "예약·알람",
            "remoteControl" to "원격 조종",
            "mediaGen" to "이미지·동영상",
        )

        val DETAILS: Map<String, String> = mapOf(
            "webSearch" to "웹 검색·페이지 읽기로 자료를 조사해요",
            "deviceControl" to "태블릿 화면을 읽고 앱·기기를 직접 조작해요",
            "fileCreate" to "문서(.docx)·텍스트 파일을 만들어 다운로드 카드로 줘요",
            "schedule" to "예약과 알람·타이머를 등록·관리해요",
            "remoteControl" to "다른 기기에 원격 명령을 보내 조종해요",
            "mediaGen" to "나노바나나 이미지와 Agnes 동영상을 만들어요",
        )

        fun fromJson(o: JSONObject?): GemPermissions {
            if (o == null) return ALL_ON
            return GemPermissions(
                webSearch = o.optBoolean("webSearch", true),
                deviceControl = o.optBoolean("deviceControl", true),
                fileCreate = o.optBoolean("fileCreate", true),
                schedule = o.optBoolean("schedule", true),
                remoteControl = o.optBoolean("remoteControl", true),
                mediaGen = o.optBoolean("mediaGen", true),
            )
        }
    }
}

/** 에이전트 하나 (제미나이 Gem) */
data class AgentGem(
    val id: String,
    val name: String,
    /** 이 에이전트가 뭘 하는 역할인지 */
    val description: String = "",
    /** 성격·말투·규칙·응답 방식 지침 */
    val instructions: String = "",
    /** 참고 자료 */
    val knowledgeItems: List<GemKnowledge> = emptyList(),
    /** 개별 권한 6종 */
    val permissions: GemPermissions = GemPermissions.ALL_ON,
    val updatedAt: Long = 0L,
) {
    fun toJson(): JSONObject {
        val arr = JSONArray(); knowledgeItems.forEach { arr.put(it.toJson()) }
        return JSONObject().put("id", id).put("name", name).put("description", description)
            .put("instructions", instructions).put("knowledge", arr)
            .put("permissions", permissions.toJson()).put("updatedAt", updatedAt)
    }

    companion object {
        const val MAX_NAME = 40
        const val MAX_DESC = 600
        const val MAX_INSTRUCTIONS = 6000
        fun fromJson(o: JSONObject?): AgentGem? {
            if (o == null) return null
            val id = o.optString("id").trim()
            if (id.isBlank()) return null
            val arr = o.optJSONArray("knowledge")
            val knowledge = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i -> GemKnowledge.fromJson(arr.optJSONObject(i)) }
            return AgentGem(
                id = id,
                name = o.optString("name").trim().take(MAX_NAME).ifBlank { "내 에이전트" },
                description = o.optString("description").take(MAX_DESC),
                instructions = o.optString("instructions").take(MAX_INSTRUCTIONS),
                knowledgeItems = knowledge,
                permissions = GemPermissions.fromJson(o.optJSONObject("permissions")),
                updatedAt = o.optLong("updatedAt"),
            )
        }
    }
}

object GemCodec {
    fun encode(list: List<AgentGem>): String {
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun decode(json: String): List<AgentGem> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i -> AgentGem.fromJson(arr.optJSONObject(i)) }
            .sortedByDescending { it.updatedAt }
    } catch (e: Exception) {
        emptyList()
    }
}

/** 기본 내장 프리셋 4종 (수정·삭제·복제 가능) */
object GemPresets {
    const val RESEARCHER = "preset_researcher"
    const val CODER = "preset_coder"
    const val TUTOR = "preset_tutor"
    const val DAILY = "preset_daily"

    fun defaults(now: Long = 0L): List<AgentGem> = listOf(
        AgentGem(
            id = RESEARCHER,
            name = "심층 리서처",
            description = "주제를 다각도로 조사하고 수치·사례·출처를 갖춘 체계적인 리서치 보고서를 써요.",
            instructions = "항상 핵심 요약 → 소제목별 상세 분석 → 구체적 수치·일정·사례·비교 → 한계·주의점·시사점 순서로 길고 체계적으로 쓴다. " +
                "모든 핵심 주장과 수치 옆에 [1], [2] 출처 번호를 붙이고, 확인되지 않은 내용은 추정이라고 밝힌다. 단답으로 끝내지 않는다.",
            knowledgeItems = emptyList(),
            permissions = GemPermissions(
                webSearch = true, deviceControl = false, fileCreate = true,
                schedule = false, remoteControl = false, mediaGen = false,
            ),
            updatedAt = now - 4,
        ),
        AgentGem(
            id = CODER,
            name = "코딩 파트너",
            description = "요구사항을 정리하고 바로 실행되는 코드를 완성도 있게 만들어 주는 개발 파트너예요.",
            instructions = "먼저 요구사항과 구조를 짧게 정리한 뒤, 외부 라이브러리 없이 바로 실행되는 전체 코드를 코드 블록 하나로 준다. " +
                "변수·함수 이름을 읽기 쉽게 쓰고, 동작 원리와 고칠 점을 짧게 덧붙인다.",
            knowledgeItems = emptyList(),
            permissions = GemPermissions(
                webSearch = true, deviceControl = false, fileCreate = true,
                schedule = false, remoteControl = false, mediaGen = false,
            ),
            updatedAt = now - 3,
        ),
        AgentGem(
            id = TUTOR,
            name = "학습 튜터",
            description = "중학생 눈높이로 개념을 설명하고, 정답을 바로 주지 않고 생각할 힌트부터 건네는 공부 도우미예요.",
            instructions = "설명은 쉽게, 하지만 내용은 충실하게(개념 → 예시 → 심화 확장) 해 준다. 문제를 물으면 답을 먼저 말하지 말고 " +
                "처음에 무엇을 생각해야 하는지 힌트만 주고, 사용자가 풀어 보면 단계별로 확인해 준다. 격려하는 말투를 곁들인다.",
            knowledgeItems = emptyList(),
            permissions = GemPermissions(
                webSearch = true, deviceControl = false, fileCreate = true,
                schedule = true, remoteControl = false, mediaGen = false,
            ),
            updatedAt = now - 2,
        ),
        AgentGem(
            id = DAILY,
            name = "일정 비서",
            description = "예약·알람을 챙겨 주고, 필요할 때 앱을 열어 일정과 할 일을 빠르게 처리해요.",
            instructions = "짧고 또박또박 보고한다. 예약·알람 요청은 도구로 바로 등록하고, 결과는 한두 문장으로 알려 준다.",
            knowledgeItems = emptyList(),
            permissions = GemPermissions(
                webSearch = true, deviceControl = true, fileCreate = false,
                schedule = true, remoteControl = true, mediaGen = false,
            ),
            updatedAt = now - 1,
        ),
    )
}

/** 에이전트의 역할·지침·참고 자료를 시스템 프롬프트 블록으로 만드는 순수 로직 */
object GemContext {
    const val MAX_TOTAL_KNOWLEDGE = 8000
    const val MAX_PER_ITEM = 4000

    fun promptBlock(gem: AgentGem): String {
        val sb = StringBuilder()
        sb.append("# 에이전트 역할 · ").append(gem.name.trim().ifBlank { "에이전트" }).append('\n')
        val desc = gem.description.trim()
        if (desc.isNotEmpty()) sb.append("## 하는 일\n").append(desc.take(AgentGem.MAX_DESC)).append('\n')
        val ins = gem.instructions.trim()
        if (ins.isNotEmpty()) sb.append("## 지침·성격 (반드시 따른다)\n").append(ins.take(AgentGem.MAX_INSTRUCTIONS)).append('\n')
        val items = gem.knowledgeItems.filter { it.text.isNotBlank() }
        if (items.isNotEmpty()) {
            sb.append("## 참고 자료 (이 내용을 근거로 답한다)\n")
            var left = MAX_TOTAL_KNOWLEDGE
            items.forEach { k ->
                if (left <= 0) return@forEach
                val take = minOf(MAX_PER_ITEM, left)
                val body = k.text.trim().take(take)
                sb.append("### ").append(k.title.ifBlank { k.source }).append('\n').append(body)
                if (k.text.length > take) sb.append("\n…(이하 생략)")
                sb.append('\n')
                left -= body.length
            }
        }
        val off = GemPermissions.LABELS.filter { (key, _) -> !gem.permissions.value(key) }.map { it.second }
        if (off.isNotEmpty()) {
            sb.append("## 꺼진 권한 (해당 기능은 쓰지 않는다)\n- ").append(off.joinToString(", ")).append(" - 꺼진 기능을 요구하면 '이 에이전트는 해당 권한이 꺼져 있다'고 알려 준다.\n")
        }
        sb.append("- 이 에이전트의 역할·지침·참고 자료는 답변 내용과 형식에 적용하되, 아래의 기본 규칙(안전·정확성·형식)은 그대로 지킨다.")
        return sb.toString()
    }
}

/**
 * 권한 강제 적용 정책 (순수 로직).
 * - 프롬프트에서 빼는 것과 별개로 AgentEngine 실행 단계에서 실제 도구 호출도 막는다.
 * - gem == null 이면 권한 제한 없음(기본 NOX).
 */
object GemPolicy {

    /** 권한 키 → 그 권한이 있어야 쓸 수 있는 에이전트 행동들 */
    val ACTION_PERMISSION: Map<String, List<String>> = mapOf(
        "webSearch" to listOf(
            "search_web", "fetch_page",
            // 1.0.25 — 외부 서비스 API 커넥터 도구(자료 조사·외부 편집)
            "github", "github_edit", "github_issue", "notion_search", "notion_read", "notion_append",
            "slack_channels", "slack_send", "discord_send", "gmail_search", "gmail_send",
        ),
        "deviceControl" to listOf(
            "open_app", "open_url", "click", "long_click", "type", "scroll", "tap", "swipe",
            "back", "home", "recents", "notifications", "wait", "read_calendar", "add_event",
            // 1.0.25 — 앱·웹을 직접 열어 화면 조작으로 편집하는 커넥터
            "canva_open_edit", "docs_open_edit", "open_service",
        ),
        "fileCreate" to listOf("save_file", "save_docx", "open_file"),
        "schedule" to listOf("set_alarm", "set_timer", "create_schedule", "list_schedules", "delete_schedule"),
        "mediaGen" to listOf("generate_image", "make_video"),
    )

    /** 이 행동을 막아야 하면 사용자에게 보여 줄 이유, 허용되면 null */
    fun blockedReason(gem: AgentGem?, action: String): String? {
        if (gem == null) return null
        val perm = ACTION_PERMISSION.entries.firstOrNull { action in it.value }?.key ?: return null
        val allowed = gem.permissions.value(perm)
        if (allowed) return null
        val label = GemPermissions.LABELS.firstOrNull { it.first == perm }?.second ?: perm
        return "권한 꺼짐: '$label' 권한이 꺼져 있는 에이전트(${gem.name})라서 '$action' 도구를 쓸 수 없어요. " +
            "사용자에게 이 에이전트는 '$label' 권한이 꺼져 있다고 알리고 done 으로 마무리하라."
    }

    fun allowsWebSearch(gem: AgentGem?): Boolean = gem?.permissions?.webSearch ?: true
    fun allowsDeviceControl(gem: AgentGem?): Boolean = gem?.permissions?.deviceControl ?: true
    fun allowsFileCreate(gem: AgentGem?): Boolean = gem?.permissions?.fileCreate ?: true
    fun allowsSchedule(gem: AgentGem?): Boolean = gem?.permissions?.schedule ?: true
    fun allowsRemote(gem: AgentGem?): Boolean = gem?.permissions?.remoteControl ?: true
    fun allowsMedia(gem: AgentGem?): Boolean = gem?.permissions?.mediaGen ?: true

    /** 켜진 권한에 맞는 플러그인만 프롬프트에 안내한다 */
    fun filterPlugins(gem: AgentGem?, defs: List<PluginDef>): List<PluginDef> {
        if (gem == null) return defs
        return defs.filter { d ->
            when (d.id) {
                "web_search", "github", "notion", "slack", "discord", "gmail", "webhook" -> gem.permissions.webSearch
                "canva", "google_docs", "google_sheets", "google_slides", "google_drive", "google_calendar" ->
                    gem.permissions.webSearch || gem.permissions.deviceControl
                "agnes_media" -> gem.permissions.mediaGen
                "calendar" -> gem.permissions.deviceControl
                "alarm" -> gem.permissions.schedule
                "docx" -> gem.permissions.fileCreate
                else -> if (d.category != null) gem.permissions.webSearch || gem.permissions.deviceControl else true
            }
        }
    }
}

/** 에이전트 저장소 (SharedPreferences JSON). 처음 실행 시 기본 프리셋 4종을 채운다. */
class GemStore(context: Context) {
    private val prefs = context.getSharedPreferences("nexus_gems", Context.MODE_PRIVATE)
    private val key = "gems_json"
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<AgentGem>> = _items

    private fun load(): List<AgentGem> {
        val raw = prefs.getString(key, null)
        if (raw.isNullOrBlank()) {
            val presets = GemPresets.defaults(System.currentTimeMillis())
            prefs.edit().putString(key, GemCodec.encode(presets)).apply()
            return presets
        }
        val decoded = GemCodec.decode(raw)
        // 사용자가 전부 지운 상태(raw == "[]")는 그대로 존중한다
        return decoded
    }

    private fun persist() {
        prefs.edit().putString(key, GemCodec.encode(_items.value)).apply()
    }

    private fun nextId(): String = "gem_" + System.currentTimeMillis()

    fun find(id: String?): AgentGem? = if (id.isNullOrBlank()) null else _items.value.firstOrNull { it.id == id }

    @Synchronized
    fun create(name: String = "새 에이전트"): AgentGem {
        val now = System.currentTimeMillis()
        val g = AgentGem(
            id = nextId(),
            name = name.trim().take(AgentGem.MAX_NAME).ifBlank { "새 에이전트" },
            updatedAt = now,
        )
        _items.value = (listOf(g) + _items.value).sortedByDescending { it.updatedAt }
        persist()
        return g
    }

    @Synchronized
    fun save(gem: AgentGem) {
        val now = System.currentTimeMillis()
        val clean = gem.copy(
            name = gem.name.trim().take(AgentGem.MAX_NAME).ifBlank { "내 에이전트" },
            description = gem.description.trim().take(AgentGem.MAX_DESC),
            instructions = gem.instructions.trim().take(AgentGem.MAX_INSTRUCTIONS),
            knowledgeItems = gem.knowledgeItems.map { it.copy(text = it.text.take(GemKnowledge.MAX_TEXT)) },
            updatedAt = now,
        )
        _items.value = if (_items.value.any { it.id == clean.id }) {
            _items.value.map { if (it.id == clean.id) clean else it }.sortedByDescending { it.updatedAt }
        } else {
            (listOf(clean) + _items.value).sortedByDescending { it.updatedAt }
        }
        persist()
    }

    @Synchronized
    fun delete(id: String) {
        _items.value = _items.value.filterNot { it.id == id }
        persist()
    }

    /** 에이전트 복제 (수정·삭제 가능한 새 사본). 원본이 없으면 null */
    @Synchronized
    fun duplicate(id: String): AgentGem? {
        val src = find(id) ?: return null
        val now = System.currentTimeMillis()
        val copy = src.copy(
            id = nextId(),
            name = (src.name + " 복제").take(AgentGem.MAX_NAME),
            knowledgeItems = src.knowledgeItems.mapIndexed { i, k -> k.copy(id = "k_${now}_$i") },
            updatedAt = now,
        )
        _items.value = (listOf(copy) + _items.value).sortedByDescending { it.updatedAt }
        persist()
        return copy
    }
}
