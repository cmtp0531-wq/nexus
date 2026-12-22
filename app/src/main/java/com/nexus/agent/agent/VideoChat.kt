package com.nexus.agent.agent

import com.nexus.agent.NexusApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.36 — 제미나이(Gemini)식 대화형 `동영상 만들기` 순수 로직.
 *
 * 사용자가 일반 채팅처럼 말하면("노을 진 미래 도시 스포츠카 달리는 영상 만들어줘") 바로 동영상을 만들고,
 * 이어지는 후속 지시("더 느리게", "밤으로 바꿔줘", "카메라 가까이")는 직전 영상 요청·대화 맥락과
 * 합쳐 완성된 수정 요청문으로 만든 뒤 [VideoRouter.generate] 가 시각 묘사 확장 + Agnes→Zhipu 폴백으로 생성한다.
 *
 * Android 의존성이 없는 순수 함수들은 단위 테스트로 그대로 검증한다.
 */
object VideoChat {
    val QUICK_RATIOS: List<String> = listOf("16:9", "9:16", "1:1", "4:3")
    val QUICK_SECONDS: List<Int> = listOf(4, 5, 6, 8, 10, 12)
    const val DEFAULT_SECONDS = 5
    const val DEFAULT_RATIO = "16:9"
    const val PRIOR_MAX_CHARS = 700
    const val CONTEXT_MAX_CHARS = 360
    const val CONTEXT_LINES = 4

    private val EDIT_WORDS = listOf(
        "바꿔", "바꾸", "변경", "수정", "고쳐", "씌워", "입혀", "벗겨", "지워", "없애", "줄여", "늘려", "키워",
        "올려", "내려", "돌려", "회전", "옮겨", "추가", "넣어", "넣고", "더해", "빼줘", "빼고", "다르게",
        "비슷하게", "말고", "대신", "느리게", "빠르게", "길게", "짧게", "이어서", "분위기로", "스타일로",
        "느낌으로", "취소",
    )
    private val STRONG_EDIT = listOf("바꿔", "바꾸", "변경", "수정", "고쳐", "씌워", "입혀", "벗겨", "지워", "없애", "추가", "빼줘", "빼고", "말고", "대신", "이어서")
    private val REFERENCE_WORDS = listOf("방금", "아까", "이거", "그거", "여기", "위에", "이 영상", "이 동영상", "이 장면")
    private val FRESH_WORDS = listOf("새로", "다른 영상", "새 동영상", "별개로", "새로 만들어")

    fun isEditFollowUp(goal: String): Boolean {
        val g = goal.trim()
        if (g.isEmpty()) return false
        if (FRESH_WORDS.any { g.contains(it) }) return false
        if (REFERENCE_WORDS.any { g.contains(it) }) return true
        // 1.0.52 — "수채화 스타일로 고양이 그려줘" 처럼 그릴 대상을 새로 말했으면 앞 결과물의 수정이 아니다
        if (Regex("만들어|생성|영상").containsMatchIn(g) && STRONG_EDIT.none { g.contains(it) }) {
            val subject = g.replace(Regex("\\S*\\s*(?:스타일|느낌|분위기|버전|색)(?:으로|로)"), " ").replace(Regex("(?:다시|한 ?번|더|좀|조금|\\S*게|그려.*|만들어.*|생성.*|영상.*|동영상.*)"), " ").trim()
            if (subject.length >= 2) return false
        }
        return EDIT_WORDS.any { g.contains(it) } || REFERENCE_WORDS.any { g.contains(it) }
    }

    fun shouldFollowUp(goal: String, hasPriorVideo: Boolean, hasRefAttachment: Boolean): Boolean =
        hasRefAttachment || (hasPriorVideo && isEditFollowUp(goal))

    fun contextSnippet(conversationContext: String, maxChars: Int = CONTEXT_MAX_CHARS): String {
        if (conversationContext.isBlank()) return ""
        val lines = conversationContext.lines()
            .map { it.trim() }
            .filter {
                it.isNotEmpty() && !it.startsWith(ConversationMemory.SUMMARY_HEADER) &&
                    !it.startsWith(ConversationMemory.RECENT_HEADER)
            }
            .takeLast(CONTEXT_LINES)
        if (lines.isEmpty()) return ""
        val joined = lines.joinToString(" / ").replace(Regex("\\s+"), " ").trim()
        return if (joined.length <= maxChars) joined else joined.take(maxChars).trimEnd() + "…"
    }

    fun followUpInput(goal: String, priorPrompt: String?, conversationContext: String, hasRefImage: Boolean): String {
        val sb = StringBuilder()
        val prior = priorPrompt?.trim()?.takeIf { it.isNotEmpty() }
        if (prior != null) sb.append("[이전 영상] ").append(prior.take(PRIOR_MAX_CHARS)).append('\n')
        else {
            val ctx = contextSnippet(conversationContext)
            if (ctx.isNotEmpty()) sb.append("[앞 대화] ").append(ctx).append('\n')
        }
        if (hasRefImage) sb.append("[참고 이미지] 바로 전에 만든 영상의 장면이나 첨부한 사진을 바탕으로 편집\n")
        sb.append("[수정 지시] ").append(goal.trim())
        return sb.toString().trim()
    }

    fun promptFor(
        goal: String,
        priorPrompt: String?,
        conversationContext: String,
        hasRefImage: Boolean,
        followUp: Boolean,
    ): String = if (followUp) followUpInput(goal, priorPrompt, conversationContext, hasRefImage) else goal.trim()

    /** 채팅 기록에서 직전 동영상 요청(사용자 메시지)을 찾는다. */
    fun lastVideoPrompt(messages: List<ChatItem>): String? {
        for (i in messages.indices.reversed()) {
            val m = messages[i]
            if (m.role == Role.NEXUS && m.generatedFiles.any { it.kind == "video" }) {
                ImageChat.requestChain(messages.take(i), ::isEditFollowUp)?.let { return it }
            }
        }
        return null
    }

    /** 채팅 기록에서 직전에 만든 동영상 파일을 찾는다 (실제 파일이 있을 때만). */
    fun lastVideoFile(messages: List<ChatItem>): File? {
        for (i in messages.indices.reversed()) {
            val m = messages[i]
            if (m.role == Role.NEXUS && m.generatedFiles.isNotEmpty()) {
                val att = m.generatedFiles.lastOrNull { it.kind == "video" } ?: continue
                val f = File(att.path)
                if (f.isFile) return f
            }
        }
        return null
    }

    /** 대화 맥락 블록([최근 대화]) 만들기 */
    fun contextFromMessages(messages: List<ChatItem>, agentName: String = "NOX"): String {
        val turns = messages.filter { it.role != Role.SYSTEM }.map {
            (if (it.role == Role.USER) "사용자" else agentName) to it.text
        }.takeLast(ConversationMemory.KEEP_RECENT_TURNS)
        return ConversationMemory.buildContextBlock("", turns)
    }

    /** 채팅·동형 화면 입력창 안내문 */
    const val PLACEHOLDER = "무엇을 영상으로 만들어볼까요?"
}

/**
 * 1.0.36 — 홈 채팅(`videoMode`)과 사이드바 `동영상` 화면이 함께 쓰는 동영상 대화 실행기.
 *  - 첨부 사진·직전 장면이 있으면 참고 이미지(첫 프레임)로 넘겨 이어서 수정한다
 *  - 후속 지시는 [VideoChat.followUpInput] 으로 합쳐 [VideoRouter.generate] 가 시각 묘사 확장 + Agnes→Zhipu 폴백으로 생성
 *  - 결과는 아웃박스에 저장해 [GeneratedFileAttachment](kind="video") 로 돌려준다 → 채팅 동영상 미리보기·다운로드 카드
 */
class VideoChatRunner(private val app: NexusApp) {

    data class Outcome(
        val ok: Boolean,
        val status: String,
        val display: String,
        val file: GeneratedFileAttachment? = null,
        val engineLabel: String = "",
        val modelUsed: String = "",
        val promptUsed: String = "",
    )

    suspend fun run(
        goal: String,
        attachments: List<ChatAttachment> = emptyList(),
        conversationContext: String = "",
        seconds: Int = VideoChat.DEFAULT_SECONDS,
        aspect: String = VideoChat.DEFAULT_RATIO,
        priorPrompt: String? = null,
        priorImage: File? = null,
        onStatus: (String) -> Unit = {},
    ): Outcome {
        val attachedRef = attachments.firstNotNullOfOrNull { it.imageJpegB64?.takeIf { b -> b.isNotBlank() } }
        val followUp = VideoChat.shouldFollowUp(goal, hasPriorVideo = priorImage != null, hasRefAttachment = attachedRef != null)
        val refB64 = attachedRef ?: if (followUp) priorImage?.let { ImageChat.encodeRefImage(it) } else null
        val prompt = VideoChat.promptFor(
            goal = goal,
            priorPrompt = priorPrompt,
            conversationContext = conversationContext,
            hasRefImage = refB64 != null,
            followUp = followUp,
        )
        val secs = seconds.coerceIn(4, 12)
        val ratio = aspect.takeIf { it in VideoChat.QUICK_RATIOS } ?: VideoChat.DEFAULT_RATIO
        val engineLabel = VideoRouting.engineLabel(app.settings.videoEngine)
        return try {
            withTimeout(TIMEOUT_MS) {
                onStatus("동영상 작업을 준비하는 중… ($engineLabel)")
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val dest = uniqueOutboxFile("nox_video_$ts.mp4")
                val dataUri = refB64?.let { "data:image/jpeg;base64,$it" }
                val req = AgnesVideoRequest(
                    prompt = prompt,
                    seconds = secs,
                    aspectRatio = ratio,
                    mode = if (dataUri != null) VideoMode.KEYFRAME else VideoMode.TEXT,
                    firstFrame = dataUri,
                )
                val out = app.videoRouter.generate(req, dest) { msg -> onStatus(msg) }
                val att = GeneratedFileAttachment.create(dest.name, "video/mp4", dest.length(), dest.absolutePath)
                val note = if (out.note.isNotBlank()) " ${out.note}" else ""
                val lead = if (followUp && refB64 != null) "이어서 수정했어요! " else ""
                Outcome(
                    ok = true,
                    status = "done",
                    display = "${lead}${out.engineLabel}로 동영상을 만들었어요 (${secs}초 · $ratio).$note 아래 카드에서 [다운로드]·[열기]·[보관함에 저장]을 고를 수 있어요.",
                    file = att,
                    engineLabel = out.engineLabel,
                    modelUsed = out.engineLabel,
                    promptUsed = prompt,
                )
            }
        } catch (e: TimeoutCancellationException) {
            Outcome(false, "failed", "동영상 생성이 너무 오래 걸려요. 잠시 뒤 다시 시도해 줘.", promptUsed = prompt)
        } catch (e: CancellationException) {
            Outcome(false, "stopped", "동영상 만들기를 멈췄어요.", promptUsed = prompt)
        } catch (e: Exception) {
            Outcome(false, "failed", e.message ?: "동영상 생성에 실패했어요.", promptUsed = prompt)
        }
    }

    private fun uniqueOutboxFile(name: String): File {
        val dir = DeviceTools.outboxDir(app)
        val clean = name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "nox_video.mp4" }
        var f = File(dir, clean)
        var n = 2
        while (f.exists()) {
            val dot = clean.lastIndexOf('.')
            val next = if (dot > 0) "${clean.substring(0, dot)}-$n.${clean.substring(dot + 1)}" else "$clean-$n"
            f = File(dir, next)
            n++
        }
        runCatching { f.createNewFile() }
        return f
    }

    companion object {
        /** 동영상 생성(Agnes 대기열 재시도·폴백 포함)을 넉넉히 기다리는 상한 */
        const val TIMEOUT_MS = 9 * 60_000L
    }
}

/**
 * 1.0.36 — 사이드바 `동영상` 화면(Screen.VIDEO) 전용 제미나이식 대화형 동영상 세션.
 * 일반 채팅과 똑같은 말풍선 목록([ChatItem])과 입력 바로 대화하며 만들고 이어서 수정한다.
 * 생성·진행되는 대화는 같은 대화 목록([com.nexus.agent.data.ChatSessionStore])에 `mode = "video"` 로 동기화 저장한다.
 */
class VideoChatStore(private val app: NexusApp) {
    private val _messages = MutableStateFlow<List<ChatItem>>(emptyList())
    val messages: StateFlow<List<ChatItem>> = _messages

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private var job: Job? = null
    @Volatile private var sessionId: Long? = null

    /** 1.0.48 — 지금 이 스토어가 보고 있는 동영상 대화방의 ChatSession id (사이드바 activeId 일치용) */
    private val _activeSessionId = MutableStateFlow<Long?>(null)
    val activeSessionId: StateFlow<Long?> = _activeSessionId

    /** 1.0.48 — 이 대화방을 현재 보고 있는 방으로 표시: 저장 activeId + 에이전트 activeSessionId(사이드바 하이라이트) 동기화 */
    private fun markActive(id: Long) {
        sessionId = id
        _activeSessionId.value = id
        app.sessionStore.setActive(id)
        app.agent.syncActiveSessionId(id)
    }

    /** 1.0.48 — 생성 중이어도 다른 동영상 대화방으로 즉시 전환한다(이전 생성 작업은 안전하게 취소). */
    fun openSession(session: com.nexus.agent.data.ChatSession) {
        if (_running.value) {
            job?.cancel(CancellationException("다른 대화방으로 전환"))
            job = null
            _running.value = false
            _status.value = ""
        }
        _messages.value = session.messages
        _status.value = ""
        markActive(session.id)
    }

    /** [activate] 가 true 면 사용자가 이 화면에서 새로 방을 만들거나 보낸 것이므로 activeId 까지 맞춘다 */
    private fun syncHistory(activate: Boolean = false) {
        val msgs = _messages.value
        if (msgs.isEmpty()) return
        val store = app.sessionStore
        val firstUser = msgs.firstOrNull { it.role == Role.USER }?.text
        val title = firstUser?.let { com.nexus.agent.data.ChatSession.titleFrom(it) } ?: com.nexus.agent.data.ChatSession.DEFAULT_TITLE
        val now = System.currentTimeMillis()
        val cur = sessionId?.let { sid -> store.sessions.value.firstOrNull { it.id == sid } }
        val id: Long
        if (cur != null) {
            store.upsert(cur.copy(title = if (cur.title == com.nexus.agent.data.ChatSession.DEFAULT_TITLE) title else cur.title, messages = msgs, updatedAt = now, mode = com.nexus.agent.data.ChatSession.MODE_VIDEO))
            id = cur.id
        } else {
            val created = store.createBackground(msgs, title = title, now = now, mode = com.nexus.agent.data.ChatSession.MODE_VIDEO)
            id = created.id
        }
        sessionId = id
        _activeSessionId.value = id
        // 1.0.48 — 새 세션 생성·전송 순간에는 이 방이 현재 보고 있는 방이므로 activeId·에이전트 activeSessionId 도 맞춘다
        if (activate) {
            app.sessionStore.setActive(id)
            app.agent.syncActiveSessionId(id)
        }
    }

    fun send(
        text: String,
        attachments: List<ChatAttachment> = emptyList(),
        seconds: Int = VideoChat.DEFAULT_SECONDS,
        aspect: String = VideoChat.DEFAULT_RATIO,
    ) {
        val t = text.trim().ifBlank { if (attachments.isNotEmpty()) "첨부한 사진을 바탕으로 동영상을 만들어 줘" else "" }
        if (t.isEmpty() || _running.value) return
        val priorPrompt = VideoChat.lastVideoPrompt(_messages.value)
        val priorImage = VideoChat.lastVideoFile(_messages.value)
        val ctx = VideoChat.contextFromMessages(_messages.value, app.settings.agentNameOr())
        val preview = attachments.firstNotNullOfOrNull { it.imageJpegB64?.takeIf { b -> b.isNotBlank() } }
        _messages.value = _messages.value + ChatItem(Role.USER, t, files = attachments.map { it.name }, userImageB64 = preview)
        syncHistory(activate = true)
        // 1.0.46 — 새 요청을 보내는 순간 이 대화방의 updatedAt 을 지금 시각으로 찍어 `최근 대화` 맨 위로 올린다
        sessionId?.let { app.sessionStore.touch(it, System.currentTimeMillis()) }
        val runSession = sessionId
        _running.value = true
        _status.value = "동영상을 만드는 중…"
        job = app.appScope.launch {
            val out = VideoChatRunner(app).run(
                goal = t,
                attachments = attachments,
                conversationContext = ctx,
                seconds = seconds,
                aspect = aspect,
                priorPrompt = priorPrompt,
                priorImage = priorImage,
                onStatus = { msg -> _status.value = msg },
            )
            // 1.0.48 — 다른 동영상 방으로 전환된 뒤 늦게 끝난 이전 생성 결과는 새 방을 덮지 않는다
            if (sessionId != runSession) return@launch
            val model = if (out.ok) out.engineLabel else ""
            _messages.value = _messages.value + ChatItem(
                role = if (out.ok) Role.NEXUS else Role.SYSTEM,
                text = out.display,
                model = model,
                generatedFiles = listOfNotNull(out.file),
            )
            syncHistory()
            // 1.0.46 — 생성이 끝나는 순간에도 이 대화방 updatedAt 을 지금 시각으로 갱신해 맨 위를 유지한다
            sessionId?.let { app.sessionStore.touch(it, System.currentTimeMillis()) }
            _running.value = false
            _status.value = ""
        }
    }

    fun stop() {
        job?.cancel(CancellationException("사용자가 중지함"))
    }

    fun clear() {
        if (_running.value) return
        _messages.value = emptyList()
        sessionId = null
        _activeSessionId.value = null
    }
}
