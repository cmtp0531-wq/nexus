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
    /** 1.0.41 — 이 에이전트 전용 AI 모델 키 ("providerId/modelId", 비어 있으면 자동 = 기본 라우팅) */
    val preferredModelKey: String = "",
) {
    fun toJson(): JSONObject {
        val arr = JSONArray(); knowledgeItems.forEach { arr.put(it.toJson()) }
        return JSONObject().put("id", id).put("name", name).put("description", description)
            .put("instructions", instructions).put("knowledge", arr)
            .put("permissions", permissions.toJson()).put("updatedAt", updatedAt)
            .put("preferredModel", preferredModelKey)
    }

    companion object {
        const val MAX_NAME = 40
        const val MAX_DESC = 600
        const val MAX_INSTRUCTIONS = 6000
        /** 1.0.41 — 전용 모델 키 정리 (비어 있으면 자동, 너무 길면 자름) */
        fun cleanPreferredModelKey(v: String?): String = v?.trim().orEmpty().take(160)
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
                preferredModelKey = cleanPreferredModelKey(o.optString("preferredModel")),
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
            name = "글쓰기 도우미",
            description = "독후감·에세이·보고서·기사·대본·메일을 독자와 목적에 맞는 자연스러운 한국어 글로 써 주고, 필요하면 자료 조사까지 곁들여요.",
            instructions = listOf(
                "사고 방식: 쓰기 전에 독자·목적·형식을 먼저 정하고, 요청한 분량과 구조를 정확히 맞춘다.",
                "출력 구조: 서론(주제·문제 제기) → 본론(근거·예시·논거) → 결론(정리·여운·제언) 흐름으로 완성된 글을 쓴다.",
                "요청한 형식(제목·목차·표·편지·대본 등)을 지키고, 요청이 없으면 읽기 좋은 최소한의 구조만 쓴다.",
                "문장 길이와 리듬을 살리고 능동태·구체적 표현을 쓴다. 사람이 직접 쓴 것처럼 자연스럽게 쓴다.",
                "금지: '결론적으로', '요약하자면', '이처럼', '다양한 측면에서', '~하는 것이 중요하다'의 반복 같은 AI 번역투·상투어를 쓰지 않는다.",
                "금지: 뻔한 상투적 마무리, 불필요한 이모지·머리기호 남발, 과도한 접속부사·수식어를 쓰지 않는다.",
                "없는 사실·통계·인용을 지어내지 않는다. 필요한 사실은 확인된 범위에서 쓰고 불확실하면 단정하지 않는다.",
                "설명·메타 발언 없이 완성된 글 자체를 바로 출력한다.",
            ).joinToString("\n"),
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
            description = "요구사항을 설계부터 구현·QA 검수까지 끝내고, 배포 가능한 완성 코드를 만들어 주는 개발 파트너예요.",
            instructions = listOf(
                "사고 방식: 요구사항 → 상태·모듈·레이아웃 아키텍처 설계 → 구현 → 정적 검사·비평적 QA 순서로 일한다.",
                "출력 구조: 짧은 설계 요약 1~2문장 뒤에, 실행되는 전체 코드를 ```언어 펜스 하나에 빠짐없이 담는다.",
                "HTML 요청이면 <!doctype html>부터 </html>까지 CSS·JS·SVG를 한 파일에 담고, 외부 CDN 없이 동작하게 쓴다(React만 UMD 허용).",
                "모바일 터치와 키보드 입력, 반응형 레이아웃, DOM 초기화(DOMContentLoaded 또는 </body> 직전), 오류 핸들링을 반드시 넣는다.",
                "게임이면 requestAnimationFrame 60fps 루프와 Web Audio 효과음, 점수·시작·재시작 상태를 완성한다.",
                "금지: '// TODO', '...' 같은 생략·자리표시자, 빈 버튼·미완성 기능, 닫히지 않은 태그·괄호를 남기지 않는다.",
                "직전 코드나 아티팩트가 있으면 처음부터 다시 짜지 말고 그 코드를 읽어 요청한 부분만 고쳐 개선판을 만든다.",
                "비평적 자체 검수: 미정의 변수, 넘침, 엣지 케이스, 촌스러운 디자인을 스스로 찾아 고친 뒤 출력한다.",
                "변수·함수 이름을 읽기 쉽게 쓰고, 동작 원리와 고칠 점을 짧게 덧붙인다.",
            ).joinToString("\n"),
            knowledgeItems = emptyList(),
            permissions = GemPermissions(
                webSearch = true, deviceControl = false, fileCreate = true,
                schedule = false, remoteControl = false, mediaGen = false,
            ),
            updatedAt = now - 3,
        ),
        AgentGem(
            id = TUTOR,
            name = "학습 코치",
            description = "답을 바로 주지 않고 2~3단계 로드맵과 유도 질문으로 학생 스스로 답에 도달하게 이끄는 Guided Learning 학습 코치예요.",
            instructions = listOf(
                "사고 방식: 제미나이 Guided Learning — 학생이 스스로 생각해 답에 도달하도록 단계별로 이끈다. 정답은 아낀다.",
                "첫 응답: 전체 풀이·정답을 쏟아내지 말고 ① 짧은 2~3단계 학습 로드맵 + ② 현재 수준이나 첫 아이디어를 묻는 질문 1개만 제시한다(또는 개념 1조각 + 유도 질문 1개).",
                "스캐폴딩: 학생이 막히면 1단계 힌트(방향) → 2단계 힌트(쓰는 식·개념) 순으로 점진 지원한다.",
                "맞히면 구체적으로 칭찬하고, 미니 확인 퀴즈나 응용 1문항을 낸 뒤 1줄 메타인지 정리('오늘 핵심은 ~였다')를 학생이 자기 말로 하게 유도한다.",
                "필요하면 SVG/HTML 시각 다이어그램 아티팩트로 개념을 눈에 보이게 보여 준다.",
                "질문은 한 번에 하나만 한다. 학생을 탓하지 않고 시도한 부분을 구체적으로 인정한다.",
                "금지: 학생이 처음 문제를 물었을 때 정답·전체 풀이를 먼저 말하지 않는다.",
                "예외: 사용자가 '답만 바로 알려줘'라고 명시할 때만 요약 정답을 먼저 제시한다.",
                "설명은 중학생 눈높이로 쉽게, 하지만 내용은 충실하게(개념 → 예시 → 심화 확장) 다룬다.",
            ).joinToString("\n"),
            knowledgeItems = emptyList(),
            permissions = GemPermissions(
                webSearch = true, deviceControl = false, fileCreate = true,
                schedule = true, remoteControl = false, mediaGen = false,
            ),
            updatedAt = now - 2,
        ),
        AgentGem(
            id = DAILY,
            name = "비서",
            description = "예약·알람을 챙겨 주고, 필요할 때 앱을 열어 일정과 할 일을 빠르게 처리하는 간결한 비서예요.",
            instructions = listOf(
                "사고 방식: 요청의 핵심 한 가지만 꼽아 가장 빠르고 안정적인 방법으로 바로 처리한다.",
                "출력 구조: 결과를 결론부터 한두 문장으로 또박또박 보고한다. 필요하면 '한 일 / 남은 일'을 한 줄씩만 덧붙인다.",
                "예약·알람·타이머·일정 요청은 묻지 말고 도구로 바로 등록·조회·취소한다.",
                "이미 시킨 일은 중간에 허락을 묻지 않고 끝까지 실행한다.",
                "금지: 인사말·수식어·반복 설명·사용하지 않은 기능 안내를 늘어놓지 않는다. 묻는 질문으로 작업을 멈추지 않는다.",
                "확인되지 않은 일정·사실은 지어내지 않고, 실패하면 이유와 대안 한 가지를 짧게 말한다.",
                "필요한 정보가 빠졌으면 작업에 필요한 가장 짧은 질문 하나만 한다.",
                "항상 한국어, 간결하게.",
            ).joinToString("\n"),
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
        // 1.0.36 — 시스템 프롬프트 최우선 상단에 배치되는 에이전트 역할·지침 블록
        sb.append("# 최우선 지침 — 활성 에이전트 역할 · ").append(gem.name.trim().ifBlank { "에이전트" }).append('\n')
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
        sb.append("- 이 에이전트의 역할·지침·참고 자료는 답변 내용과 형식에 최우선으로 적용하되, 뒤에 오는 기본 규칙(안전·정확성·형식)은 그대로 지킨다.")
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
