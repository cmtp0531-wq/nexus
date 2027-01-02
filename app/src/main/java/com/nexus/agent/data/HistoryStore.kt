package com.nexus.agent.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** 한 단계의 실행 기록 */
data class StepLog(
    val n: Int,
    val thought: String,
    val action: String,
    val args: String,
    val observation: String,
    val model: String,
    val ms: Long,
    val ok: Boolean,
) {
    fun toJson() = JSONObject()
        .put("n", n).put("thought", thought).put("action", action).put("args", args)
        .put("obs", observation).put("model", model).put("ms", ms).put("ok", ok)

    companion object {
        fun fromJson(o: JSONObject) = StepLog(
            o.optInt("n"), o.optString("thought"), o.optString("action"), o.optString("args"),
            o.optString("obs"), o.optString("model"), o.optLong("ms"), o.optBoolean("ok", true)
        )
    }
}

/** 끝난 작업 하나의 기록 */
data class TaskRecord(
    val id: Long,
    val goal: String,
    val result: String,
    val status: String,          // done | failed | stopped
    val steps: List<StepLog>,
    val startedAt: Long,
    val endedAt: Long,
) {
    fun toJson(): JSONObject {
        val arr = JSONArray(); steps.forEach { arr.put(it.toJson()) }
        return JSONObject().put("id", id).put("goal", goal).put("result", result).put("status", status)
            .put("steps", arr).put("start", startedAt).put("end", endedAt)
    }

    companion object {
        fun fromJson(o: JSONObject): TaskRecord {
            val arr = o.optJSONArray("steps") ?: JSONArray()
            return TaskRecord(
                o.optLong("id"), o.optString("goal"), o.optString("result"), o.optString("status"),
                (0 until arr.length()).map { StepLog.fromJson(arr.getJSONObject(it)) },
                o.optLong("start"), o.optLong("end")
            )
        }
    }
}

/** 작업 기록 (최근 100개, 앱 내부 저장소의 JSON 파일) */
class HistoryStore(context: Context) {
    private val file = File(context.filesDir, "history.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<TaskRecord>> = _items

    private fun load(): List<TaskRecord> = try {
        if (!file.exists()) emptyList() else {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { TaskRecord.fromJson(arr.getJSONObject(it)) }
        }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(r: TaskRecord) {
        val rec = if (_items.value.any { it.id == r.id }) r.copy(id = (_items.value.maxOf { it.id }) + 1) else r
        val list = (listOf(rec) + _items.value).take(100)
        _items.value = list
        save(list)
    }

    @Synchronized
    fun delete(id: Long) {
        val list = _items.value.filterNot { it.id == id }
        _items.value = list
        save(list)
    }

    @Synchronized
    fun clear() {
        _items.value = emptyList()
        save(emptyList())
    }

    private fun save(list: List<TaskRecord>) {
        val arr = JSONArray(); list.forEach { arr.put(it.toJson()) }
        file.writeText(arr.toString())
    }
}

/** 사용자 기억 (AI 가 매번 참고하는 짧은 메모). 1.0.57 — category 로 기본·취향·맥락·직접 구분 */
data class MemoryItem(
    val id: Long,
    val text: String,
    val time: Long,
    val category: String = MemoryStore.CATEGORY_DIRECT,
)

class MemoryStore(context: Context) {
    private val file = File(context.filesDir, "memory.json")
    private val _items = MutableStateFlow(load())
    val items: StateFlow<List<MemoryItem>> = _items

    /** 1.0.57 — 기억이 바뀔 때마다 같은 계정 동기화에 알린다 */
    var onChange: (() -> Unit)? = null
    private var suppressOnChange = false

    private fun load(): List<MemoryItem> = try {
        if (!file.exists()) emptyList() else parseJson(file.readText())
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun add(text: String, category: String = CATEGORY_DIRECT) {
        val t = text.trim()
        if (t.isEmpty() || _items.value.any { it.text == t }) return
        val id = maxOf(System.currentTimeMillis(), (_items.value.maxOfOrNull { it.id } ?: 0L) + 1)
        val list = _items.value + MemoryItem(id, t.take(300), System.currentTimeMillis(), cleanCategory(category))
        _items.value = list.takeLast(60)
        save()
        notifyChange()
    }

    @Synchronized
    fun delete(id: Long) {
        _items.value = _items.value.filterNot { it.id == id }
        save()
        notifyChange()
    }

    @Synchronized
    fun clear() {
        _items.value = emptyList()
        save()
        notifyChange()
    }

    /** 1.0.57 — 같은 계정 동기화용 기억 JSON (MemoryItem 배열) */
    fun exportJson(): String = encode(_items.value)

    /**
     * 1.0.57 — 클라우드의 기억 JSON 을 현재 목록과 병합한다 (글자 기준 중복 제거, 더 최근 time·category 우선).
     * 바뀐 것이 있으면 true. onChange 로 다시 업로드하지 않는다.
     */
    @Synchronized
    fun mergeFromCloud(cloudJson: String): Boolean {
        val merged = mergeJson(encode(_items.value), cloudJson)
        val list = parseJson(merged)
        if (list == _items.value) return false
        suppressOnChange = true
        try {
            _items.value = list
            save()
        } finally {
            suppressOnChange = false
        }
        return true
    }

    private fun notifyChange() {
        if (!suppressOnChange) onChange?.invoke()
    }

    private fun save() {
        file.writeText(encode(_items.value))
    }

    companion object {
        const val CATEGORY_BASIC = "기본"
        const val CATEGORY_TASTE = "취향"
        const val CATEGORY_CONTEXT = "맥락"
        const val CATEGORY_DIRECT = "직접"
        val CATEGORIES: List<String> = listOf(CATEGORY_BASIC, CATEGORY_TASTE, CATEGORY_CONTEXT, CATEGORY_DIRECT)

        /** 알려진 카테고리만 허용하고, 모르는 값(옜 JSON 의 빈 값 포함)은 "직접" 으로 둔다 */
        fun cleanCategory(raw: String?): String = raw?.trim()?.takeIf { it in CATEGORIES } ?: CATEGORY_DIRECT

        /** 기억 목록을 JSON 문자열로 만든다 (화면·파일·클라우드 공용) */
        fun encode(items: List<MemoryItem>): String {
            val arr = JSONArray()
            items.forEach { arr.put(JSONObject().put("id", it.id).put("text", it.text).put("time", it.time).put("category", it.category)) }
            return arr.toString()
        }

        /** JSON 문자열을 기억 목록으로 읽는다. category 가 없는 1.0.56 이전 JSON 은 "직접" 으로 호환한다 */
        fun parseJson(raw: String?): List<MemoryItem> = try {
            if (raw.isNullOrBlank()) emptyList() else {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    val text = o.optString("text").trim()
                    if (text.isEmpty()) return@mapNotNull null
                    MemoryItem(
                        o.optLong("id"),
                        text,
                        o.optLong("time"),
                        cleanCategory(o.optString("category", CATEGORY_DIRECT)),
                    )
                }
            }
        } catch (e: Exception) {
            emptyList()
        }

        /**
         * 두 기억 JSON 을 글자 기준으로 합친다.
         * 같은 글자는 더 최근 time 이긴 쪽을 남기고, 새 글자는 더한 뒤 time 오름차순으로 최대 60개만 유지한다.
         */
        fun mergeJson(localJson: String?, cloudJson: String?): String {
            val byText = LinkedHashMap<String, MemoryItem>()
            (parseJson(localJson) + parseJson(cloudJson)).forEach { m ->
                val prev = byText[m.text]
                if (prev == null || m.time > prev.time) byText[m.text] = m
            }
            val list = byText.values.sortedWith(compareBy<MemoryItem> { it.time }.thenBy { it.id }).takeLast(60)
            return encode(list)
        }
    }
}

// ─────────── 대화 세션 (ChatGPT식 왼쪽 사이드바) ───────────

/** 대화방 하나. 메시지 목록과 제목·마지막 수정 시각을 함께 보관한다. */
data class ChatSession(
    val id: Long,
    val title: String,
    val messages: List<com.nexus.agent.agent.ChatItem>,
    val createdAt: Long,
    val updatedAt: Long,
    /** 1.0.23 — 프로젝트 안에서 시작한 대화면 그 프로젝트 id (지시사항·참고 자료가 자동 적용된다) */
    val projectId: Long? = null,
    /** 1.0.25 — 연결된 커스텀 에이전트(Gem) id (역할·성격·참고 자료·개별 권한이 이 대화에 적용된다) */
    val gemId: String? = null,
    /** 1.0.32 — 오래된 대화(최근 5턴 이전)의 롤링 요약(400자 내외). 모든 AI·모드 전환에서 맥락을 이어 간다 */
    val rollingSummary: String = "",
    /** 1.0.32 — 이 롤링 요약에 이미 접어 넣은 오래된 대화 턴 수 */
    val summarizedCount: Int = 0,
    /**
     * 1.0.36 — 이 대화가 만들어진/진행된 모드.
     * "general" | "image" | "video" | "coding" | "writing" | "learning" | "search" | "deep" | "team"
     * 사이드바 대화 목록의 모드 배지와, 누를 때 해당 화면·모드로 복원하는 데 쓴다.
     */
    val mode: String = MODE_GENERAL,
    /**
     * 1.0.45 — 로컬 AI 전용 대화방인지. 인터넷이 끊겼을 때 `로컬 AI 새 채팅으로 전환` 으로 만든
     * 별도 채팅방으로, 온라인 채팅방과 섞이지 않게 분리한다. 이 방에서는 인터넷이 다시 연결돼도
     * 온디바이스·LAN 로컬 AI 로만 답한다.
     */
    val isLocalOnly: Boolean = false,
    /**
     * 1.0.53 — 제목이 자동 생성인지(첫 프롬프트 요약 또는 아직 AI 요지 제목 전).
     * false 면 사용자가 직접 바꿨거나 이미 AI 제목을 한 번 붙인 방이라 AI 가 다시 덮어쓰지 않는다.
     */
    val autoTitle: Boolean = true,
) {
    fun toJson(): JSONObject {
        val arr = JSONArray()
        messages.forEach { m ->
            val o = JSONObject().put("role", m.role.name).put("text", m.text)
                .put("time", m.time).put("model", m.model).put("id", m.id)
            if (m.sources.isNotEmpty()) {
                val src = JSONArray()
                m.sources.forEach { s -> src.put(JSONObject().put("n", s.n).put("title", s.title).put("url", s.url).put("snippet", s.snippet)) }
                o.put("sources", src)
            }
            if (m.files.isNotEmpty()) {
                val f = JSONArray(); m.files.forEach { f.put(it) }
                o.put("files", f)
            }
            // 1.0.24 — 깊게 생각하기: 답변 아래 '참여 AI 분석 N건' 카드를 다시 열 수 있게 저장한다
            if (m.deepOpinions.isNotEmpty()) {
                val d = JSONArray()
                m.deepOpinions.forEach { op ->
                    d.put(
                        JSONObject().put("perspective", op.perspective).put("model", op.model)
                            .put("text", op.text).put("summary", op.summary)
                    )
                }
                o.put("deepOpinions", d)
            }
            // 1.0.25 — 생성된 파일 다운로드 카드 정보를 대화방에 함께 저장한다
            if (m.generatedFiles.isNotEmpty()) {
                val g = JSONArray(); m.generatedFiles.forEach { g.put(it.toJson()) }
                o.put("generatedFiles", g)
            }
            // 1.0.43 — 인용 답장 · 이모지 리액션을 대화방에 함께 저장한다
            if (m.replyToId != 0L || m.replyToText.isNotBlank()) {
                o.put("replyToId", m.replyToId).put("replyToSender", m.replyToSender).put("replyToText", m.replyToText)
            }
            if (m.reactions.isNotEmpty()) {
                val r = JSONArray(); m.reactions.forEach { r.put(it) }
                o.put("reactions", r)
            }
            // 1.0.45 — 카톡식 읽음 표시 · 전송 실패 상태도 대화방에 함께 저장한다
            if (m.unreadCount > 0) o.put("unreadCount", m.unreadCount)
            if (m.justReadAt > 0L) o.put("justReadAt", m.justReadAt)
            if (m.sendFailed) o.put("sendFailed", true)
            // 1.0.55 — ✨ 프롬프트 자동수정으로 다듬은 프롬프트 캡션
            if (m.refinedPrompt.isNotBlank()) o.put("refinedPrompt", m.refinedPrompt)
            // 1.0.80 — 클로드식 사고 과정 로그 (완료 후에도 접힌 카드로 남긴다)
            if (m.thinkingLog.isNotBlank()) o.put("thinkingLog", m.thinkingLog)
            // 1.0.115 — 단일 글쓰기 박스(WRITING_BOX) 결과 표시 유지
            if (m.writingBox) o.put("writingBox", true)
            arr.put(o)
        }
        return JSONObject().put("id", id).put("title", title).put("messages", arr)
            .put("createdAt", createdAt).put("updatedAt", updatedAt)
            .also { o -> projectId?.let { o.put("projectId", it) } }
            .also { o -> gemId?.takeIf { it.isNotBlank() }?.let { o.put("gemId", it) } }
            .also { o -> if (rollingSummary.isNotBlank()) o.put("rollingSummary", rollingSummary) }
            .also { o -> if (summarizedCount > 0) o.put("summarizedCount", summarizedCount) }
            .also { o -> if (mode.isNotBlank() && mode != MODE_GENERAL) o.put("mode", cleanMode(mode)) }
            .also { o -> if (isLocalOnly) o.put("localOnly", true) }
            .also { o -> if (!autoTitle) o.put("autoTitle", false) }
    }

    companion object {
        const val DEFAULT_TITLE = "새 대화"
        const val MAX_TITLE = 30

        // ── 1.0.36 — 모든 모드 대화 목록 통합용 모드 상수 ──
        const val MODE_GENERAL = "general"
        const val MODE_IMAGE = "image"
        const val MODE_VIDEO = "video"
        const val MODE_CODING = "coding"
        const val MODE_WRITING = "writing"
        const val MODE_LEARNING = "learning"
        const val MODE_SEARCH = "search"
        const val MODE_DEEP = "deep"
        const val MODE_TEAM = "team"

        val ALL_MODES = listOf(MODE_GENERAL, MODE_IMAGE, MODE_VIDEO, MODE_CODING, MODE_WRITING, MODE_LEARNING, MODE_SEARCH, MODE_DEEP, MODE_TEAM)

        fun cleanMode(raw: String?): String = raw?.trim()?.lowercase()?.takeIf { it in ALL_MODES } ?: MODE_GENERAL

        /** 사이드바·기록 목록에 붙는 슬림 모드 배지 라벨 (일반 대화는 배지 없음 → "") */
        fun modeLabel(mode: String?): String = when (cleanMode(mode)) {
            MODE_IMAGE -> "이미지"
            MODE_VIDEO -> "동영상"
            MODE_CODING -> "코딩"
            MODE_WRITING -> "글쓰기"
            MODE_LEARNING -> "학습"
            MODE_SEARCH -> "검색"
            MODE_DEEP -> "심층"
            MODE_TEAM -> "자동화"
            else -> ""
        }

        /** 누를 때 복원할 설정 모드(능력 토글) 키. 일반 대화는 "" */
        fun settingsModeKey(mode: String?): String = when (cleanMode(mode)) {
            MODE_CODING -> "coding"
            MODE_WRITING -> "writing"
            MODE_LEARNING -> "learning"
            MODE_SEARCH -> "search"
            MODE_DEEP -> "deep"
            else -> ""
        }

        /** 대화 모드별 슬림 배지 색 인덱스 (UI 에서 팔레트 선택용) */
        fun modeColorKey(mode: String?): String = cleanMode(mode)


        /**
         * 1.0.51 — 예전 버전이 새 대화·초기 시작 때 자동으로 넣던 시작 인사 말풍선인지 판별한다.
         * `"안녕하세요, NOX 입니다. 무엇을 할까요? 말하거나 입력해 주세요."` (에이전트 이름만 달라질 수 있다)
         */
        private val AUTO_GREETING = Regex("^안녕하세요,\\s*.+입니다\\.\\s*무엇을 할까요\\?\\s*말하거나 입력해 주세요\\.?$")

        fun isAutoGreeting(item: com.nexus.agent.agent.ChatItem): Boolean =
            item.role == com.nexus.agent.agent.Role.NEXUS && AUTO_GREETING.matches(item.text.trim())

        /** 1.0.51 — 저장된 옛 대화방에 남아 있는 자동 시작 인사 말풍선만 걷어낸다 (사용자 말풍선·일반 AI 답변은 그대로). */
        fun stripLegacyGreetings(messages: List<com.nexus.agent.agent.ChatItem>): List<com.nexus.agent.agent.ChatItem> =
            if (messages.none { isAutoGreeting(it) }) messages else messages.filterNot { isAutoGreeting(it) }

        /** 첫 사용자 메시지에서 대화방 제목을 만든다. */
        fun titleFrom(text: String): String {
            val line = text.trim().lineSequence().firstOrNull().orEmpty()
                .replace(Regex("\\s+"), " ").trim()
            return line.take(MAX_TITLE).trim().ifBlank { DEFAULT_TITLE }
        }

        fun fromJson(o: JSONObject): ChatSession {
            val arr = o.optJSONArray("messages") ?: JSONArray()
            val messages = (0 until arr.length()).mapNotNull { i ->
                val m = arr.optJSONObject(i) ?: return@mapNotNull null
                val role = runCatching {
                    com.nexus.agent.agent.Role.valueOf(m.optString("role").uppercase())
                }.getOrDefault(com.nexus.agent.agent.Role.NEXUS)
                com.nexus.agent.agent.ChatItem(
                    role = role,
                    text = m.optString("text"),
                    time = m.optLong("time"),
                    model = m.optString("model"),
                    id = m.optLong("id", 0L).takeIf { it > 0L } ?: UniqueIds.next(),
                    sources = m.optJSONArray("sources")?.let { a ->
                        (0 until a.length()).mapNotNull { i ->
                            val s = a.optJSONObject(i) ?: return@mapNotNull null
                            com.nexus.agent.agent.WebSource(s.optInt("n", i + 1), s.optString("title"), s.optString("url"), s.optString("snippet"))
                        }
                    }.orEmpty(),
                    files = m.optJSONArray("files")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } } }.orEmpty(),
                    deepOpinions = m.optJSONArray("deepOpinions")?.let { a ->
                        (0 until a.length()).mapNotNull { i ->
                            val op = a.optJSONObject(i) ?: return@mapNotNull null
                            com.nexus.agent.agent.DeepOpinion(
                                perspective = op.optString("perspective"),
                                model = op.optString("model"),
                                text = op.optString("text"),
                                summary = op.optString("summary"),
                            )
                        }
                    }.orEmpty(),
                    generatedFiles = m.optJSONArray("generatedFiles")?.let { a ->
                        (0 until a.length()).mapNotNull { i -> com.nexus.agent.agent.GeneratedFileAttachment.fromJson(a.optJSONObject(i)) }
                    }.orEmpty(),
                    replyToId = m.optLong("replyToId", 0L),
                    replyToSender = m.optString("replyToSender"),
                    replyToText = m.optString("replyToText"),
                    reactions = m.optJSONArray("reactions")?.let { a ->
                        (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } }
                    }.orEmpty(),
                    unreadCount = m.optInt("unreadCount", 0).coerceAtLeast(0),
                    justReadAt = m.optLong("justReadAt", 0L),
                    sendFailed = m.optBoolean("sendFailed", false),
                    refinedPrompt = m.optString("refinedPrompt"),
                    thinkingLog = m.optString("thinkingLog"),
                    writingBox = m.optBoolean("writingBox", false),
                )
            }
            return ChatSession(
                id = o.optLong("id"),
                title = o.optString("title").ifBlank { DEFAULT_TITLE },
                // 1.0.51 — 이전 버전이 자동으로 심어 둔 시작 인사 말풍선은 불러올 때 걷어낸다
                messages = stripLegacyGreetings(messages),
                createdAt = o.optLong("createdAt"),
                updatedAt = o.optLong("updatedAt"),
                projectId = o.optLong("projectId", 0L).takeIf { it > 0L },
                gemId = o.optString("gemId").trim().takeIf { it.isNotBlank() },
                rollingSummary = o.optString("rollingSummary", ""),
                summarizedCount = o.optInt("summarizedCount", 0).coerceAtLeast(0),
                mode = cleanMode(o.optString("mode", MODE_GENERAL)),
                isLocalOnly = o.optBoolean("localOnly", false),
                autoTitle = o.optBoolean("autoTitle", true),
            )
        }

        /** 사이드바에 보여 줄 마지막 시각 (오늘은 시:분, 어제는 '어제', 그 외 날짜) */
        fun timeLabel(at: Long, now: Long = System.currentTimeMillis(), tz: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
            if (at <= 0L) return ""
            val fmtDay = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).apply { timeZone = tz }
            val cNow = java.util.Calendar.getInstance(tz).apply { timeInMillis = now }
            val cAt = java.util.Calendar.getInstance(tz).apply { timeInMillis = at }
            val today = fmtDay.format(cNow.time)
            val that = fmtDay.format(cAt.time)
            if (today == that) return java.text.SimpleDateFormat("HH:mm", java.util.Locale.KOREA).apply { timeZone = tz }.format(java.util.Date(at))
            val yesterday = java.util.Calendar.getInstance(tz).apply {
                timeInMillis = now; add(java.util.Calendar.DAY_OF_YEAR, -1)
            }
            if (fmtDay.format(yesterday.time) == that) return "어제"
            return if (cNow.get(java.util.Calendar.YEAR) == cAt.get(java.util.Calendar.YEAR)) {
                java.text.SimpleDateFormat("M월 d일", java.util.Locale.KOREA).apply { timeZone = tz }.format(java.util.Date(at))
            } else {
                java.text.SimpleDateFormat("yyyy.M.d", java.util.Locale.US).apply { timeZone = tz }.format(java.util.Date(at))
            }
        }
    }
}

/**
 * 1.0.53 — 채팅 제목을 AI 가 요지로 짓게 하는 순수 로직 (단위 테스트 대상).
 * 사용자 지시: "채팅 제목을 ai가 요지 파악해서 적어야지 왜 첫 프롬프트 그대로 적고있어"
 *  - 첫 질문 + 첫 답변 앞부분을 가장 빠른 경량 AI 에게 주고 10~18자 한국어 명사형 제목을 받는다.
 *  - 받은 제목에서 따옴표·마침표·줄바꿈·접두어("제목:")를 걷어 낸다.
 *  - 사용자가 직접 바꿨거나 이미 AI 제목이 붙은 방(autoTitle=false)은 덮어쓰지 않는다.
 */
object ChatTitle {
    /** 제목 길이 상한 (1.0.129 — 18 → 24자: 한국어 제목이 중간에 잘리던 문제 수리) */
    const val MAX_CHARS = 24
    const val MAX_INPUT_CHARS = 400

    fun system(): String =
        "너는 대화방 제목을 짓는 도우미다. 첫 질문과 첫 답변을 읽고 대화의 핵심 요지를 10~24자의 깔끔한 한국어 명사형 제목 하나로만 답하라. " +
            "따옴표·마침표·물음표·번호·설명 문장·접두어('제목:')를 붙이지 말고 제목 글자만 출력하라."

    fun user(question: String, answer: String): String =
        "첫 질문:\n" + question.trim().take(MAX_INPUT_CHARS) + "\n\n첫 답변:\n" + answer.trim().take(MAX_INPUT_CHARS) + "\n\n제목:"

    /** 모델이 준 제목에서 따옴표·마침표·줄바꿈·접두어를 걷어 내고 24자 안으로 다듬는다. 못 쓰면 빈 문자열 */
    fun sanitize(raw: String): String {
        var t = raw.trim().lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        if (t.startsWith("```")) t = t.removePrefix("```").removeSuffix("```").trim()
        t = t.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '『', '』', '`', '*', '_', '·', ' ')
        t = t.replace(Regex("^(?:대화\\s*)?(?:제목|타이틀)\\s*[:：\\-]\\s*"), "").trim()
        t = t.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '『', '』', '`', '*', '_', '·', ' ', ':', '：')
        t = t.replace(Regex("[\\r\\n\\t]+"), " ").replace(Regex("\\s+"), " ").trim()
        t = t.trimEnd('.', '。', '…', '!', '?')
        t = t.trim('"', '\'', '“', '”', '『', '」', '「', '`', '*', ' ', ':', '：')
        if (t.isEmpty()) return ""
        if (t.length > MAX_CHARS) {
            // 1.0.129 — 글자 중간을 칼질하지 말고 공백(어절) 경계에서 깔끔하게 자른다 (단일 긴 어절일 때만 take)
            val cut = t.take(MAX_CHARS)
            val lastSpace = cut.lastIndexOf(' ')
            t = (if (lastSpace >= 4) cut.substring(0, lastSpace) else cut).trim().trimEnd('.', '…', ' ', ',')
        }
        // 기호뿐이라 글자가 없는 응답은 버린다
        return if (t.any { it.isLetterOrDigit() }) t else ""
    }

    /** 자동 제목인 방에만 AI 제목을 1회 반영한다. 사용자가 직접 바꿨거나 이미 적용된 방이면 null */
    fun applyTo(session: ChatSession, aiTitle: String): ChatSession? {
        if (!session.autoTitle) return null
        val t = sanitize(aiTitle)
        if (t.isBlank()) return null
        return session.copy(title = t, autoTitle = false)
    }
}

/** 세션 JSON 직렬화 (단위 테스트에서 파일 없이 검증할 수 있게 분리) */
object SessionCodec {
    /**
     * 1.0.46 — 대화방 목록은 항상 `updatedAt` 내림차순. 같은 시각이면 더 늦게 만든/갱신한 쪽(createdAt·id)이 위로 온다.
     * 호출 쪽이 갱신한 세션을 맨 앞에 넣고 stable 정렬하므로 같은 updatedAt 이어도 "나중에 갱신된 방"이 위에 남는다.
     */
    val ORDER: Comparator<ChatSession> = compareByDescending<ChatSession> { it.updatedAt }
        .thenByDescending { it.createdAt }
        .thenByDescending { it.id }

    /** 중복 id 방어(같은 id 는 먼저 들어온 최신 항목만) + 최신순 정렬 */
    fun sort(sessions: List<ChatSession>): List<ChatSession> = sessions.distinctBy { it.id }.sortedWith(ORDER)

    fun encode(sessions: List<ChatSession>): String {
        val arr = JSONArray()
        sessions.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun decode(json: String): List<ChatSession> = try {
        val arr = JSONArray(json)
        sort((0 until arr.length()).mapNotNull { i -> arr.optJSONObject(i)?.let { ChatSession.fromJson(it) } }
            .filter { it.id != 0L })
    } catch (e: Exception) {
        emptyList()
    }
}

/** 대화방 목록을 앱 내부 저장소(chat_sessions.json)에 보관한다. */
/**
 * 1.0.112 — 멀티기기 인터넷 채팅 동기화: 같은 대화방의 두 사본을 메시지 합집합(union)으로 병합한다 (순수 Kotlin · 단위 테스트 대상).
 *  - 어느 한쪽에만 있는 메시지도 절대 사라지지 않는다 (두 기기에서 번갈아 대화해도 메시지 유실 0).
 *  - 같은 메시지 id 는 updatedAt 이 더 최신인 세션 쪽 내용을 남긴다.
 *  - 순서는 time → id 오름차순.
 *  - 제목은 최신 쪽을 따르되 한쪽에서 사용자가 직접 바꾼 제목(autoTitle=false)을 존중한다.
 */
object ChatSessionMerge {
    /** 메시지 식별 키: id 가 있으면 id, 없으면 (role·time·text) 조합 */
    fun messageKey(m: com.nexus.agent.agent.ChatItem): String =
        if (m.id > 0L) "id:${m.id}" else "k:${m.role.name}|${m.time}|${m.text.hashCode()}"

    fun merge(local: ChatSession, cloud: ChatSession): ChatSession {
        if (local.id != cloud.id) return if (cloud.updatedAt > local.updatedAt) cloud else local
        val cloudNewer = cloud.updatedAt > local.updatedAt
        val newer = if (cloudNewer) cloud else local
        val older = if (cloudNewer) local else cloud
        val byKey = LinkedHashMap<String, com.nexus.agent.agent.ChatItem>()
        older.messages.forEach { byKey[messageKey(it)] = it }
        newer.messages.forEach { byKey[messageKey(it)] = it }
        val mergedMsgs = byKey.values.sortedWith(
            compareBy<com.nexus.agent.agent.ChatItem>({ it.time }, { it.id })
        ).takeLast(200)
        val newerAuto = newer.autoTitle
        val olderAuto = older.autoTitle
        val useOlderTitle = newerAuto && !olderAuto
        val title = if (useOlderTitle) older.title else newer.title
        val autoTitle = if (useOlderTitle) false else newerAuto
        val (summary, summarized) = if (local.summarizedCount >= cloud.summarizedCount) {
            local.rollingSummary to local.summarizedCount
        } else {
            cloud.rollingSummary to cloud.summarizedCount
        }
        val created = listOf(local.createdAt, cloud.createdAt).filter { it > 0L }.minOrNull() ?: newer.createdAt
        return newer.copy(
            title = title,
            messages = mergedMsgs,
            createdAt = created,
            updatedAt = maxOf(local.updatedAt, cloud.updatedAt),
            rollingSummary = summary,
            summarizedCount = summarized,
            autoTitle = autoTitle,
            projectId = newer.projectId ?: older.projectId,
            gemId = newer.gemId ?: older.gemId,
        )
    }
}

/**
 * 1.0.111 — 사이드바 최근 대화 목록 필터: 메시지가 0개인 빈 "새 대화" 세션은 첫 메시지를 보내기 전까지 목록에 보이지 않는다.
 * (새 대화를 눌렀다는 이유만으로 사이드바에 빈 방이 바로 추가되던 문제 수리)
 */
fun visibleSidebarSessions(sessions: List<ChatSession>): List<ChatSession> =
    sessions.filter { it.messages.isNotEmpty() }

/**
 * 1.0.113 — 삭제된 대화방의 묘비(tombstone): 방 id -> 삭제 시각(ms).
 *  - 클라우드 대화 기록은 메시지 합집합(union)으로 병합되므로, 삭제 사실을 기록하지 않으면
 *    방금 지운 방이 클라우드에서 즉시 되살아난다(사용자: "아니 대화를 지웠는데 안지워짐").
 *  - 묘비는 다른 기기와 방 id 별 **더 최신 삭제 시각(max)** 으로 합쳐지고, 최근 200개 · 90일만 보관한다.
 *  - 묘비 시각보다 더 나중에 갱신된 세션(updatedAt > deletedAt)이면 같은 id 라도 새 활동으로 보고 살린다.
 */
object SessionTombstones {
    const val MAX_TOMBSTONES = 200
    const val RETENTION_MS = 90L * 24 * 60 * 60 * 1000
    const val EMPTY = "{}"

    /** JSON({"방id": 삭제시각}) 을 id->시각 맵으로 읽는다. 깨진 값·0 이하는 버린다 */
    fun parse(raw: String?): Map<Long, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<Long, Long>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val id = k.toLongOrNull() ?: continue
            val at = o.optLong(k, 0L)
            if (id > 0L && at > 0L) out[id] = at
        }
        return out
    }

    /** 맵을 JSON({"방id": 삭제시각}) 으로 만든다 (최근 삭제 순) */
    fun encode(map: Map<Long, Long>): String {
        val o = JSONObject()
        map.entries
            .filter { it.key > 0L && it.value > 0L }
            .sortedByDescending { it.value }
            .forEach { (id, at) -> o.put(id.toString(), at) }
        return o.toString()
    }

    /** 최근 [MAX_TOMBSTONES] 개 · [RETENTION_MS] 안의 묘비만 남긴다 */
    fun prune(map: Map<Long, Long>, now: Long): Map<Long, Long> {
        val cutoff = now - RETENTION_MS
        return map.entries
            .filter { it.key > 0L && it.value > 0L && it.value >= cutoff }
            .sortedByDescending { it.value }
            .take(MAX_TOMBSTONES)
            .associate { it.key to it.value }
    }

    /** 로컬 묘비에 새 삭제를 더하고 정리한 맵 */
    fun add(map: Map<Long, Long>, id: Long, at: Long): Map<Long, Long> =
        prune(map + (id to at), now = maxOf(at, map.values.maxOrNull() ?: 0L))

    /** id 별 더 최신 삭제 시각(max) 합집합 (최근 200개 유지) */
    fun mergeMaps(local: Map<Long, Long>, cloud: Map<Long, Long>): Map<Long, Long> {
        val byId = LinkedHashMap<Long, Long>()
        local.forEach { (id, at) -> if (id > 0L && at > 0L) byId[id] = at }
        cloud.forEach { (id, at) -> if (id > 0L && at > 0L) byId[id] = maxOf(byId[id] ?: at, at) }
        val anchor = byId.values.maxOrNull() ?: 0L
        return prune(byId, now = anchor)
    }

    fun merge(localJson: String?, cloudJson: String?): String =
        encode(mergeMaps(parse(localJson), parse(cloudJson)))

    /** 묘비에 덮인 세션인가 — 묘비 시각 이후에 새로 갱신된 세션이면 살린다 */
    fun isDeleted(map: Map<Long, Long>, sessionId: Long, updatedAt: Long): Boolean {
        val at = map[sessionId] ?: return false
        return updatedAt <= at
    }

    /** 로컬 묘비 중 클라우드에 아직 없거나 더 최신인 것이 있는가 (되돌려 올리기 필요 판별) */
    fun hasLocalOnly(localJson: String?, cloudJson: String?): Boolean {
        val cloud = parse(cloudJson)
        for ((id, at) in parse(localJson)) {
            if (at > (cloud[id] ?: 0L)) return true
        }
        return false
    }
}

class ChatSessionStore(context: Context) {
    private val file = File(context.filesDir, "chat_sessions.json")
    private val activeFile = File(context.filesDir, "chat_active.txt")
    /** 1.0.113 — 삭제 묘비 저장 파일 (방 id -> 삭제 시각 JSON) */
    private val deletedFile = File(context.filesDir, "chat_deleted.json")
    private val _sessions = MutableStateFlow(load())
    val sessions: StateFlow<List<ChatSession>> = _sessions
    /** 1.0.113 — 삭제 묘비 맵 (메모리 캐시 · 파일에 영구 저장) */
    private var deleted: Map<Long, Long> = loadDeleted()

    init {
        // 1.0.46 — 불러온 기존 대화방의 최대 id 보다 새 id 가 반드시 커지게 보정해 중복 id 를 막는다
        UniqueIds.ensureAbove(_sessions.value.maxOfOrNull { it.id } ?: 0L)
    }

    var activeId: Long? = readActive()

    /** 1.0.56 — 대화가 저장될 때마다 같은 계정 동기화에 알린다 */
    var onChange: (() -> Unit)? = null
    private var suppressOnChange = false

    private fun loadDeleted(): Map<Long, Long> = try {
        if (!deletedFile.exists()) emptyMap() else SessionTombstones.parse(deletedFile.readText())
    } catch (e: Exception) {
        emptyMap()
    }

    private fun saveDeleted() {
        runCatching { deletedFile.writeText(SessionTombstones.encode(deleted)) }
    }

    /** 1.0.113 — 클라우드로 올릴 삭제 묘비 JSON ({} 또는 {"방id":삭제시각,...}) */
    fun deletedSessionsJson(): String = SessionTombstones.encode(deleted)

    /** 1.0.113 — 테스트·진단용: 현재 저장된 삭제 묘비 맵 */
    fun deletedSessionsMap(): Map<Long, Long> = deleted

    /**
     * 1.0.113 — 다른 기기에서 내려온 삭제 묘비를 로컬에 합치고, 묘비에 덮인 로컬 대화방을 지운다.
     * 바뀐 것이 있으면 true. (onChange 로 다시 업로드하지 않는다 — FirebaseSync 가 필요 시 pushBack)
     */
    @Synchronized
    fun applyTombstones(mergedJson: String): Boolean {
        val merged = SessionTombstones.parse(mergedJson)
        val now = maxOf(System.currentTimeMillis(), merged.values.maxOrNull() ?: 0L)
        val nextDeleted = SessionTombstones.prune(merged, now)
        val tombChanged = nextDeleted != deleted
        val before = _sessions.value
        val kept = before.filterNot { SessionTombstones.isDeleted(nextDeleted, it.id, it.updatedAt) }
        val sessionsChanged = kept.size != before.size
        if (!tombChanged && !sessionsChanged) return false
        deleted = nextDeleted
        suppressOnChange = true
        try {
            if (sessionsChanged) {
                _sessions.value = kept
                if (activeId != null && kept.none { it.id == activeId }) {
                    activeId = null
                    saveActive()
                }
                save()
            }
            saveDeleted()
        } finally {
            suppressOnChange = false
        }
        return true
    }

    /** 1.0.112 — 클라우드 대화방을 방 id 별로 **메시지 합집합(union)** 병합한다. 바뀐 것이 있으면 true */
    @Synchronized
    fun mergeFromCloud(cloudJson: String): Boolean = mergeFromCloud(cloudJson, deleted)

    /**
     * 1.0.113 — 삭제 묘비([deletedMap])에 덮인 세션(updatedAt <= deletedAt)은 클라우드에 있어도 되살리지 않는다.
     * 나머지 방은 1.0.112 처럼 메시지 합집합(union)으로 병합한다.
     */
    @Synchronized
    fun mergeFromCloud(cloudJson: String, deletedMap: Map<Long, Long>): Boolean {
        val cloud = runCatching { SessionCodec.decode(cloudJson) }.getOrDefault(emptyList())
        val visibleCloud = cloud.filterNot { c -> SessionTombstones.isDeleted(deletedMap, c.id, c.updatedAt) }
        val byId = LinkedHashMap<Long, ChatSession>()
        _sessions.value.forEach { s -> if (!SessionTombstones.isDeleted(deletedMap, s.id, s.updatedAt)) byId[s.id] = s }
        var changed = byId.size != _sessions.value.size
        visibleCloud.forEach { c ->
            val cur = byId[c.id]
            // 1.0.112 — updatedAt 승자 선택만 하면 다른 기기의 새 메시지가 통째로 무시된다 → 같은 방은 메시지 합집합으로 병합
            val merged = if (cur == null) c else ChatSessionMerge.merge(cur, c)
            if (cur == null || merged != cur) {
                byId[c.id] = merged
                changed = true
            }
        }
        if (!changed) return false
        suppressOnChange = true
        try {
            _sessions.value = SessionCodec.sort(byId.values.toList()).take(100)
            UniqueIds.ensureAbove(_sessions.value.maxOfOrNull { it.id } ?: 0L)
            save()
        } finally {
            suppressOnChange = false
        }
        return true
    }

    fun exportJson(): String = SessionCodec.encode(_sessions.value)

    /**
     * 1.0.112 — 클라우드 업로드용 대화 기록 JSON (Firestore 문서 1MiB 한도 보호).
     * 최근 갱신 순으로 [maxBytes] 안에 들어가는 만큼만 담고, 마지막 방은 최신 메시지부터 잘라 맞춘다.
     * 용량 초과로 설정 문서 전체 쓰기가 실패해 "다른 기기와 채팅이 안 이어지던" 문제를 막는다.
     */
    fun exportJsonForCloud(maxBytes: Int = CLOUD_HISTORY_MAX_BYTES): String {
        // 1.0.113 — 문서 전체(enc_payload + enc_extras) 1MiB 보호: 설정·API 키가 실패하지 않도록
        //          기록 상한을 문서 예산 안(CloudDocBudget.defaultHistoryBytes)으로 한 번 더 제한한다
        val limit = minOf(maxBytes, CloudDocBudget.defaultHistoryBytes())
        val arr = JSONArray()
        var used = 2
        // 1.0.113 — 묘비에 덮인 방은 실수로라도 클라우드에 싣지 않는다
        val alive = _sessions.value.filterNot { SessionTombstones.isDeleted(deleted, it.id, it.updatedAt) }
        for (s in alive.sortedWith(SessionCodec.ORDER)) {
            val o = s.toJson()
            val full = o.toString()
            val fullBytes = full.toByteArray(Charsets.UTF_8).size
            if (used + fullBytes + 1 <= limit) {
                arr.put(o)
                used += fullBytes + 1
                continue
            }
            // 통째로 안 들어가면 메시지를 뒤(최신)에서부터 잘라 넣어 본다
            val msgs = o.optJSONArray("messages") ?: JSONArray()
            val probe = JSONObject(o.toString())
            var fit = false
            for (cut in 1..msgs.length()) {
                val tail = JSONArray()
                for (j in (msgs.length() - cut) until msgs.length()) msgs.optJSONObject(j)?.let { tail.put(it) }
                probe.put("messages", tail)
                val ps = probe.toString()
                val psBytes = ps.toByteArray(Charsets.UTF_8).size
                if (used + psBytes + 1 <= limit) {
                    arr.put(JSONObject(probe.toString()))
                    used += psBytes + 1
                    fit = true
                    break
                }
            }
            if (!fit && arr.length() == 0) {
                // 최근 방 하나조차 한도를 넘으면 메시지 없이라도 제목·메타는 올린다
                probe.put("messages", JSONArray())
                arr.put(probe)
            }
            break
        }
        return arr.toString()
    }

    private fun load(): List<ChatSession> = try {
        if (!file.exists()) emptyList() else SessionCodec.decode(file.readText())
    } catch (e: Exception) {
        emptyList()
    }

    private fun readActive(): Long? = runCatching {
        if (!activeFile.exists()) null else activeFile.readText().trim().toLongOrNull()
    }.getOrNull()

    private fun nextId(): Long = UniqueIds.next()

    @Synchronized
    fun create(messages: List<com.nexus.agent.agent.ChatItem>, title: String = ChatSession.DEFAULT_TITLE, now: Long = System.currentTimeMillis(), projectId: Long? = null, gemId: String? = null, mode: String = ChatSession.MODE_GENERAL, localOnly: Boolean = false): ChatSession {
        val s = ChatSession(nextId(), title.ifBlank { ChatSession.DEFAULT_TITLE }, messages, now, now, projectId, gemId?.takeIf { it.isNotBlank() }, mode = ChatSession.cleanMode(mode), isLocalOnly = localOnly)
        _sessions.value = SessionCodec.sort(listOf(s) + _sessions.value)
        save()
        setActive(s.id)
        return s
    }

    /** 1.0.23 — 예약 실행 결과처럼 보고 있지 않는 곳에 대화방을 만들 때 (현재 대화방은 그대로 둔다) */
    @Synchronized
    fun createBackground(messages: List<com.nexus.agent.agent.ChatItem>, title: String = ChatSession.DEFAULT_TITLE, now: Long = System.currentTimeMillis(), projectId: Long? = null, gemId: String? = null, mode: String = ChatSession.MODE_GENERAL, localOnly: Boolean = false): ChatSession {
        val keepActive = activeId
        val s = ChatSession(nextId(), title.ifBlank { ChatSession.DEFAULT_TITLE }, messages, now, now, projectId, gemId?.takeIf { it.isNotBlank() }, mode = ChatSession.cleanMode(mode), isLocalOnly = localOnly)
        _sessions.value = SessionCodec.sort(listOf(s) + _sessions.value).take(100)
        save()
        // 1.0.48 — 백그라운드 생성은 사용자가 보고 있는 대화방(activeId)을 절대 바꾸지 않는다
        if (activeId != keepActive) setActive(keepActive)
        return s
    }

    @Synchronized
    fun upsert(session: ChatSession) {
        val cur = _sessions.value
        // 1.0.46 — 갱신된 방을 목록 맨 앞으로 꺼내 stable 정렬한다. 같은 updatedAt 이어도 방금 갱신한 방이 위로 온다.
        val merged = listOf(session) + cur.filterNot { it.id == session.id }
        _sessions.value = SessionCodec.sort(merged).take(100)
        save()
    }

    /**
     * 1.0.48 — 백그라운드 동기화(자동화·예약 등) 전용 저장.
     * 대화 내용만 갱신하고 사용자가 보고 있는 대화방(activeId)은 절대 바꾸지 않는다(사이드바 하이라이트·화면 탈취 방지).
     */
    @Synchronized
    fun upsertBackground(session: ChatSession) {
        val keepActive = activeId
        upsert(session)
        if (activeId != keepActive) setActive(keepActive)
    }

    /**
     * 1.0.53 — AI 가 지은 제목을 자동 제목인 방에만 1회 반영한다.
     * 사용자가 직접 바꾼 방(autoTitle=false)과 이미 AI 제목이 붙은 방은 덮어쓰지 않는다.
     */
    @Synchronized
    fun applyAutoTitle(id: Long, aiTitle: String): Boolean {
        val cur = _sessions.value.firstOrNull { it.id == id } ?: return false
        val next = ChatTitle.applyTo(cur, aiTitle) ?: return false
        upsert(next)
        return true
    }

    /** 1.0.53 — 사용자가 직접 제목을 바꿀 때. 이후 AI 자동 제목이 덮어쓰지 않는다 (autoTitle=false) */
    @Synchronized
    fun renameByUser(id: Long, newTitle: String): ChatSession? {
        val cur = _sessions.value.firstOrNull { it.id == id } ?: return null
        val t = newTitle.trim().replace(Regex("\\s+"), " ").take(ChatSession.MAX_TITLE).ifBlank { cur.title }
        val next = cur.copy(title = t, autoTitle = false)
        upsert(next)
        return next
    }

    /** 1.0.46 — 이미지·동영상 스튜디오에서 새 요청/생성 시작·완료 시 그 방을 즉시 맨 위로 올린다 */
    @Synchronized
    fun touch(id: Long, now: Long = System.currentTimeMillis()): ChatSession? {
        val cur = _sessions.value.firstOrNull { it.id == id } ?: return null
        val next = cur.copy(updatedAt = now)
        upsert(next)
        return next
    }

    @Synchronized
    fun delete(id: Long) {
        // 1.0.113 — 삭제 사실을 묘비로 영구 기록해 클라우드 합집합 병합에서 되살아나지 않게 한다
        val now = System.currentTimeMillis()
        deleted = SessionTombstones.add(deleted, id, now)
        saveDeleted()
        _sessions.value = _sessions.value.filterNot { it.id == id }
        if (activeId == id) activeId = null
        save()
        saveActive()
    }

    @Synchronized
    fun clear() {
        _sessions.value = emptyList()
        activeId = null
        deleted = emptyMap()
        runCatching { deletedFile.delete() }
        save()
        saveActive()
    }

    fun setActive(id: Long?) {
        activeId = id
        saveActive()
    }

    private fun save() {
        runCatching { file.writeText(SessionCodec.encode(_sessions.value)) }
        if (!suppressOnChange) onChange?.invoke()
    }

    private fun saveActive() {
        runCatching {
            if (activeId == null) activeFile.delete() else activeFile.writeText(activeId.toString())
        }
    }

    companion object {
        /** 1.0.112 — Firestore 문서 한도(1MiB) 안에서 대화 기록에 쓸 최대 바이트 (UTF-8 저장 기준 여유 30%) */
        const val CLOUD_HISTORY_MAX_BYTES = 700_000
    }
}
