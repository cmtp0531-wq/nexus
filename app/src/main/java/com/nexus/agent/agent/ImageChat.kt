package com.nexus.agent.agent

import android.util.Base64
import com.nexus.agent.NexusApp
import com.nexus.agent.ai.ImageRouting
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
 * 1.0.35 — 제미나이(Gemini) 스타일 대화형 `이미지 만들기` 순수 로직.
 *
 * 사용자가 일반 채팅처럼 말하면("고양이 그려줘") 바로 이미지를 만들고,
 * 이어지는 후속 지시("이제 밤하늘 배경으로 바꿔줘", "모자 씌워줘")는 직전 이미지 요청·대화 맥락과
 * 합쳐 완성된 수정 요청문으로 만든 뒤 [com.nexus.agent.ai.ImageRouter.translatePromptIfNeeded] 가
 * 30~80단어 영어 시각 묘사 프롬프트로 번역하게 한다.
 *
 * Android 의존성이 없는 순수 함수들([isEditFollowUp]·[shouldFollowUp]·[followUpInput]·[promptFor]·
 * [contextSnippet]·[lastImagePrompt])은 단위 테스트로 그대로 검증한다.
 */
object ImageChat {
    /** 홈 채팅 입력창 위 배지에 붙는 컴팩트 비율 칩 (1:1 · 16:9 · 9:16 · 4:3) */
    val QUICK_RATIOS: List<String> = listOf("1:1", "16:9", "9:16", "4:3")

    /** [이전 이미지] 에 붙이는 직전 요청 최대 길이 */
    const val PRIOR_MAX_CHARS = 700
    /** [앞 대화] 에 붙이는 대화 맥락 최대 길이 */
    const val CONTEXT_MAX_CHARS = 360
    /** [앞 대화] 에 쓸 최근 줄 수 */
    const val CONTEXT_LINES = 4

    /** 후속 수정을 요청하는 표현 (바꿔·씌워·입혀·추가·넣어·지워·빼 …) */
    private val EDIT_WORDS = listOf(
        "바꿔", "바꾸", "변경", "수정", "고쳐", "씌워", "씌우", "입혀", "입히", "벗겨",
        "지워", "없애", "줄여", "늘려", "키워", "올려", "내려", "돌려", "회전", "옮겨",
        "추가", "넣어", "넣고", "더해", "빼줘", "빼고", "다르게", "비슷하게", "말고", "대신",
        "느낌으로", "스타일로", "분위기로", "버전으로", "색으로",
    )

    /** 앞 그림을 고치라는 뜻이 분명한 말 */
    private val STRONG_EDIT = listOf("바꿔", "바꾸", "변경", "수정", "고쳐", "씌워", "씌우", "입혀", "벗겨", "지워", "없애", "추가", "빼줘", "빼고", "말고", "대신")

    /** 직전 이미지·첨부 사진을 가리키는 표현 */
    private val REFERENCE_WORDS = listOf("방금", "아까", "이거", "그거", "여기", "위에", "이 사진", "이 이미지", "이 그림")

    /** 새로 그리라는 신호 (후속 수정 판단에서 제외) */
    private val FRESH_WORDS = listOf("새로", "다른 그림", "새 이미지", "별개로", "새로 그려", "새로 만들어")

    /**
     * 이번 지시가 직전 이미지에 대한 후속 수정인지 판단한다.
     *  - 수정 동사(바꿔·씌워·추가·지워…)나 참조 표현(방금·이거·위에…)이 있으면 true
     *  - "새로 그려줘"처럼 명백히 새 그림을 요청하면 false
     */
    fun isEditFollowUp(goal: String): Boolean {
        val g = goal.trim()
        if (g.isEmpty()) return false
        if (FRESH_WORDS.any { g.contains(it) }) return false
        if (REFERENCE_WORDS.any { g.contains(it) }) return true
        // 1.0.52 — "수채화 스타일로 고양이 그려줘" 처럼 그릴 대상을 새로 말했으면 앞 결과물의 수정이 아니다
        if (Regex("그려|만들어|생성").containsMatchIn(g) && STRONG_EDIT.none { g.contains(it) }) {
            val subject = g.replace(Regex("\\S*\\s*(?:스타일|느낌|분위기|버전|색)(?:으로|로)"), " ").replace(Regex("(?:다시|한 ?번|더|좀|조금|\\S*게|그려.*|만들어.*|생성.*)"), " ").trim()
            if (subject.length >= 2) return false
        }
        return EDIT_WORDS.any { g.contains(it) } || REFERENCE_WORDS.any { g.contains(it) }
    }

    /**
     * 후속 수정으로 처리할지 결정한다.
     *  - 참고할 사진(첨부 사진)이 있으면 항상 후속(편집)
     *  - 직전에 만든 이미지가 있고 이번 지시가 수정·참조 표현이면 후속
     */
    fun shouldFollowUp(goal: String, hasPriorImage: Boolean, hasRefAttachment: Boolean): Boolean =
        hasRefAttachment || (hasPriorImage && isEditFollowUp(goal))

    /** `[최근 대화]` 블록에서 마지막 몇 줄만 뽑아 한 줄 맥락으로 축약한다. */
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

    /**
     * 후속 수정 지시를 직전 이미지 요청·대화 맥락과 합쳐 하나의 이미지 요청문으로 만든다.
     * 이 문자열은 `ImageRouter.translatePromptIfNeeded` 로 넘어가 완성된 영어 시각 묘사 프롬프트가 된다.
     *  - [priorPrompt] 가 있으면 `[이전 이미지]` 로 앞에 붙인다
     *  - 없으면 [conversationContext] 에서 최근 대화 몇 줄을 `[앞 대화]` 로 붙인다
     *  - 참고 이미지(첨부 사진·직전 생성 이미지)가 함께 전달되면 `[참고 이미지]` 표시를 더한다
     */
    fun followUpInput(goal: String, priorPrompt: String?, conversationContext: String, hasRefImage: Boolean): String {
        val sb = StringBuilder()
        val prior = priorPrompt?.trim()?.takeIf { it.isNotEmpty() }
        if (prior != null) {
            sb.append("[이전 이미지] ").append(prior.take(PRIOR_MAX_CHARS)).append('\n')
        } else {
            val ctx = contextSnippet(conversationContext)
            if (ctx.isNotEmpty()) sb.append("[앞 대화] ").append(ctx).append('\n')
        }
        if (hasRefImage) sb.append("[참고 이미지] 바로 전에 만든 이미지나 첨부한 사진을 바탕으로 편집\n")
        sb.append("[수정 지시] ").append(goal.trim())
        return sb.toString().trim()
    }

    /** 후속 수정이면 [followUpInput], 새 그림이면 원래 요청을 그대로 돌려준다. */
    fun promptFor(
        goal: String,
        priorPrompt: String?,
        conversationContext: String,
        hasRefImage: Boolean,
        followUp: Boolean,
    ): String = if (followUp) followUpInput(goal, priorPrompt, conversationContext, hasRefImage) else goal.trim()

    /** 채팅 기록에서 직전 이미지 요청(사용자 메시지)을 찾는다. */
    fun lastImagePrompt(messages: List<ChatItem>): String? {
        for (i in messages.indices.reversed()) {
            val m = messages[i]
            if (m.role == Role.NEXUS && m.generatedFiles.any { it.kind == "image" }) {
                requestChain(messages.take(i), ::isEditFollowUp)?.let { return it }
            }
        }
        return null
    }

    /**
     * 1.0.52 — 마지막 수정 요청 하나만 넘기면 처음에 무엇을 그렸는지 잊는다("모자 씌워줘" → 누구에게?).
     * 새로 만든 요청부터 그 뒤의 수정들을 순서대로 이어 준다.
     */
    fun requestChain(before: List<ChatItem>, isEdit: (String) -> Boolean): String? {
        val asks = before.filter { it.role == Role.USER && it.text.isNotBlank() }.map { it.text.trim() }
        if (asks.isEmpty()) return null
        val start = (asks.lastIndex downTo 0).firstOrNull { !isEdit(asks[it]) } ?: 0
        val chain = asks.subList(start, asks.size)
        return if (chain.size <= 1) chain.first() else (listOf(chain.first()) + chain.drop(1).takeLast(5)).joinToString(" → ")
    }

    /** 채팅 기록에서 직전에 만든 이미지 파일을 찾는다 (아웃박스에 실제로 있는 파일만). */
    fun lastImageFile(messages: List<ChatItem>): File? {
        for (i in messages.indices.reversed()) {
            val m = messages[i]
            if (m.role == Role.NEXUS && m.generatedFiles.isNotEmpty()) {
                val att = m.generatedFiles.lastOrNull { it.kind == "image" } ?: continue
                val f = File(att.path)
                if (f.isFile) return f
            }
        }
        return null
    }

    /** 사이드바 `이미지` 화면 전용 세션의 대화 맥락 블록([최근 대화])을 만든다. */
    fun contextFromMessages(messages: List<ChatItem>, agentName: String = "NOX"): String {
        val turns = messages.filter { it.role != Role.SYSTEM }.map {
            (if (it.role == Role.USER) "사용자" else agentName) to it.text
        }.takeLast(ConversationMemory.KEEP_RECENT_TURNS)
        return ConversationMemory.buildContextBlock("", turns)
    }

    /** 직전 이미지 파일을 참고 이미지용 JPEG Base64 로 줄여 읽는다 (최대 [maxDim]px). */
    fun encodeRefImage(file: File, maxDim: Int = 1024): String? = runCatching {
        val bmp = VideoEditor.decodeBitmap(file, maxDim) ?: return null
        val b64 = Base64.encodeToString(VideoEditor.bitmapJpeg(bmp, 86), Base64.NO_WRAP)
        bmp.recycle()
        b64
    }.getOrNull()
}

/**
 * 1.0.35 — 홈 채팅(`imageMode`)과 사이드바 `이미지` 화면이 함께 쓰는 이미지 대화 실행기.
 *
 *  - 첨부 사진이나 직전 턴에 만든 이미지가 있으면 참고 이미지(refImages)로 넘겨 이어서 수정한다
 *  - 후속 지시는 [ImageChat.followUpInput] 으로 직전 요청·대화 맥락과 합쳐
 *    `ImageRouter.generate` → `translatePromptIfNeeded` 가 완성된 영어 시각 묘사 프롬프트로 번역하게 한다
 *  - 결과 이미지는 아웃박스에 저장해 [GeneratedFileAttachment] 로 돌려준다(채팅 카드에서 다운로드·열기·보관함 저장)
 *  - 중지(CancellationException)면 status="stopped", 실패면 status="failed" 로 안전하게 결과를 돌려준다
 */
class ImageChatRunner(private val app: NexusApp) {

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
        ratio: String = app.settings.imageRatio,
        priorPrompt: String? = null,
        priorImage: File? = null,
        onStatus: (String) -> Unit = {},
    ): Outcome {
        val attachedRef = attachments.firstNotNullOfOrNull { it.imageJpegB64?.takeIf { b -> b.isNotBlank() } }
        val followUp = ImageChat.shouldFollowUp(goal, hasPriorImage = priorImage != null, hasRefAttachment = attachedRef != null)
        val refB64 = attachedRef ?: if (followUp) priorImage?.let { ImageChat.encodeRefImage(it) } else null
        val refs = listOfNotNull(refB64)
        val prompt = ImageChat.promptFor(
            goal = goal,
            priorPrompt = priorPrompt,
            conversationContext = conversationContext,
            hasRefImage = refs.isNotEmpty(),
            followUp = followUp,
        )
        val engineLabel = ImageRouting.engineLabel(app.settings.imageEngine)
        return try {
            withTimeout(TIMEOUT_MS) {
                onStatus("이미지를 그리는 중… ($engineLabel)")
                val res = app.imageRouter.generate(prompt, ratio, app.settings.imageModel, refs, app.settings.imageEngine)
                onStatus("이미지를 저장하는 중…")
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val bytes = Base64.decode(res.imageB64, Base64.DEFAULT)
                val ext = if (res.mime.contains("jpeg") || res.mime.contains("jpg")) "jpg" else "png"
                val out = DeviceTools.saveBytesToOutbox(app, "${ImageRouting.filePrefix(res.engine)}_$ts.$ext", bytes, res.mime)
                val att = out.attachment
                if (!out.ok || att == null) {
                    Outcome(false, "failed", "이미지를 저장하지 못했어요: ${out.message}", promptUsed = prompt)
                } else {
                    val used = if (res.engine == ImageRouting.NANO) res.modelUsed.ifBlank { "나노바나나" } else res.modelUsed
                    val note = if (res.note.isNotBlank()) " ${res.note}" else ""
                    val lead = if (followUp && refs.isNotEmpty()) "이어서 수정했어요! " else ""
                    Outcome(
                        ok = true,
                        status = "done",
                        display = "${lead}${res.engineLabel}로 그렸어요 ($used · $ratio).$note 아래 카드에서 [다운로드]·[열기]·[보관함에 저장]을 고를 수 있어요.",
                        file = att,
                        engineLabel = res.engineLabel,
                        modelUsed = used,
                        promptUsed = prompt,
                    )
                }
            }
        } catch (e: TimeoutCancellationException) {
            Outcome(false, "failed", "이미지 생성이 너무 오래 걸려요. 잠시 뒤 다시 시도해 줘.", promptUsed = prompt)
        } catch (e: CancellationException) {
            Outcome(false, "stopped", "이미지 만들기를 멈췄어요.", promptUsed = prompt)
        } catch (e: Exception) {
            Outcome(false, "failed", e.message ?: "이미지 생성에 실패했어요.", promptUsed = prompt)
        }
    }

    companion object {
        /** 이미지 생성 + 번역 + 무료 엔진 1회 재시도까지 넉넉히 기다리는 상한 */
        const val TIMEOUT_MS = 3 * 60_000L
    }
}

/**
 * 1.0.35 — 사이드바 `이미지` 화면(Screen.IMAGE) 전용 제미나이식 대화형 이미지 세션.
 * 일반 채팅과 똑같은 말풍선 목록([ChatItem])과 입력 바로 연속 대화하며 이미지를 만들고 이어서 수정한다.
 * 홈 채팅의 `imageMode` 와 같은 [ImageChatRunner] 를 공유한다.
 *
 * 1.0.36 — 생성·진행되는 대화를 같은 대화 목록([com.nexus.agent.data.ChatSessionStore])에
 * `mode = "image"` 로 실시간 동기화 저장한다. 사이드바 `최근 대화` 에서 누르면 [openSession] 으로 이어서 대화한다.
 */
class ImageChatStore(private val app: NexusApp) {
    private val _messages = MutableStateFlow<List<ChatItem>>(emptyList())
    val messages: StateFlow<List<ChatItem>> = _messages

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status

    private var job: Job? = null
    /** 1.0.61 — 방별로 진행 중인 생성 job. 다른 방으로 가도 죽이지 않고 백그라운드에서 완료한다 */
    private val jobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()
    /** 1.0.61 — 방별 진행 상태 문구 (지금 보고 있는 방일 때만 _status 로 노출) */
    private val statusBySession = java.util.concurrent.ConcurrentHashMap<Long, String>()
    /** 1.0.36 — 지금 대화가 저장된 ChatSession id (대화 목록과 연결) */
    @Volatile private var sessionId: Long? = null

    /** 1.0.48 — 지금 이 스토어가 보고 있는 이미지 대화방의 ChatSession id (사이드바 activeId 일치용) */
    private val _activeSessionId = MutableStateFlow<Long?>(null)
    val activeSessionId: StateFlow<Long?> = _activeSessionId

    /** 1.0.48 — 이 대화방을 현재 보고 있는 방으로 표시: 저장 activeId + 에이전트 activeSessionId(사이드바 하이라이트) 동기화 */
    private fun markActive(id: Long) {
        sessionId = id
        _activeSessionId.value = id
        app.sessionStore.setActive(id)
        app.agent.syncActiveSessionId(id)
    }

    /**
     * 1.0.36 — 사이드바 대화 목록에서 저장된 이미지 대화를 다시 연다.
     * 1.0.48 — activeId·에이전트 activeSessionId 동기화.
     * 1.0.61 — 같은 방으로 돌아왔을 때는 진행 중인 생성을 절대 취소하지 않고 `_running`·`_status`·`_messages` 를
     *          그대로 유지한 채 활성 표시만 갱신한다. 다른 방을 열 때도 이전 방의 job 을 죽이지 않고
     *          백그라운드에서 완료되어 그 방의 저장 기록(sessionStore)에 붙게 둔다.
     */
    fun openSession(session: com.nexus.agent.data.ChatSession) {
        if (MediaChatPolicy.isSameSession(session.id, sessionId)) {
            markActive(session.id)
            return
        }
        val targetRunning = jobs[session.id]?.isActive == true
        val stored = app.sessionStore.sessions.value.firstOrNull { it.id == session.id }?.messages ?: session.messages
        _messages.value = stored
        _running.value = targetRunning
        _status.value = statusBySession[session.id].orEmpty()
        markActive(session.id)
    }

    /** 1.0.61 — 다른 방을 보는 동안 끝난 이 방(runSession)의 결과를 그 방 저장 기록에만 붙인다 */
    private fun appendToStoredSession(sid: Long, item: ChatItem) {
        val store = app.sessionStore
        val cur = store.sessions.value.firstOrNull { it.id == sid } ?: return
        store.upsertBackground(cur.copy(messages = (cur.messages + item).takeLast(200), updatedAt = System.currentTimeMillis()))
    }

    /** 1.0.61 — 보고 있는 방이 [sid] 일 때만 상태 문구를 화면에 반영한다 */
    private fun updateStatus(sid: Long, msg: String) {
        if (msg.isBlank()) statusBySession.remove(sid) else statusBySession[sid] = msg
        if (MediaChatPolicy.shouldUpdateVisibleState(sid, sessionId)) _status.value = msg
    }

    /** 1.0.36 — 지금 대화를 같은 대화 목록에 `mode = "image"` 로 동기화 저장한다.
     *  [activate] 가 true 면 사용자가 이 화면에서 새로 방을 만들거나 보낸 것이므로 activeId 까지 맞춘다 */
    private fun syncHistory(activate: Boolean = false) {
        val msgs = _messages.value
        if (msgs.isEmpty()) return
        val store = app.sessionStore
        val firstUser = msgs.firstOrNull { it.role == Role.USER }?.text
        val title = firstUser?.let { com.nexus.agent.data.ChatSession.titleFrom(it) } ?: com.nexus.agent.data.ChatSession.DEFAULT_TITLE
        val now = System.currentTimeMillis()
        val id = sessionId
        val cur = id?.let { sid -> store.sessions.value.firstOrNull { it.id == sid } }
        val finalId: Long
        if (cur != null) {
            store.upsert(cur.copy(title = if (cur.title == com.nexus.agent.data.ChatSession.DEFAULT_TITLE) title else cur.title, messages = msgs, updatedAt = now, mode = com.nexus.agent.data.ChatSession.MODE_IMAGE))
            finalId = cur.id
        } else {
            val created = store.createBackground(msgs, title = title, now = now, mode = com.nexus.agent.data.ChatSession.MODE_IMAGE)
            finalId = created.id
        }
        sessionId = finalId
        _activeSessionId.value = finalId
        // 1.0.48 — 새 세션 생성·전송 순간에는 이 방이 현재 보고 있는 방이므로 activeId·에이전트 activeSessionId 도 맞춘다
        if (activate) {
            app.sessionStore.setActive(finalId)
            app.agent.syncActiveSessionId(finalId)
        }
    }

    fun send(text: String, attachments: List<ChatAttachment> = emptyList(), ratio: String = app.settings.imageRatio) {
        val t = text.trim().ifBlank { if (attachments.isNotEmpty()) "첨부한 사진을 바탕으로 이미지를 만들어 줘" else "" }
        if (t.isEmpty() || _running.value) return
        val priorPrompt = ImageChat.lastImagePrompt(_messages.value)
        val priorImage = ImageChat.lastImageFile(_messages.value)
        val ctx = ImageChat.contextFromMessages(_messages.value, app.settings.agentNameOr())
        val preview = attachments.firstNotNullOfOrNull { it.imageJpegB64?.takeIf { b -> b.isNotBlank() } }
        _messages.value = _messages.value + ChatItem(Role.USER, t, files = attachments.map { it.name }, userImageB64 = preview)
        syncHistory(activate = true)
        // 1.0.46 — 새 요청을 보내는 순간 이 대화방의 updatedAt 을 지금 시각으로 찍어 `최근 대화` 맨 위로 올린다
        sessionId?.let { app.sessionStore.touch(it, System.currentTimeMillis()) }
        val runSession = sessionId ?: return
        _running.value = true
        updateStatus(runSession, "이미지를 그리는 중…")
        // 1.0.61 — 방별 job 을 따로 보관한다. 다른 방으로 가도 취소하지 않고 백그라운드에서 끝까지 만든 뒤
        //          그 방의 저장 기록(sessionStore)에 결과를 붙인다. 지금 보고 있는 방일 때만 화면 상태를 갱신한다.
        val newJob = app.appScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val out = ImageChatRunner(app).run(
                goal = t,
                attachments = attachments,
                conversationContext = ctx,
                ratio = ratio,
                priorPrompt = priorPrompt,
                priorImage = priorImage,
                onStatus = { msg -> updateStatus(runSession, msg) },
            )
            val model = if (out.ok) listOf(out.engineLabel, out.modelUsed).filter { it.isNotBlank() }.joinToString(" · ") else ""
            val result = ChatItem(
                role = if (out.ok) Role.NEXUS else Role.SYSTEM,
                text = out.display,
                model = model,
                generatedFiles = listOfNotNull(out.file),
            )
            if (MediaChatPolicy.shouldUpdateVisibleState(runSession, sessionId)) {
                _messages.value = _messages.value + ChatItem(
                    role = if (out.ok) Role.NEXUS else Role.SYSTEM,
                    text = out.display,
                    model = model,
                    generatedFiles = listOfNotNull(out.file),
                )
                syncHistory()
            } else {
                // 다른 방을 보는 중: 화면은 건드리지 않고 그 방의 저장 기록에만 결과를 붙인다
                appendToStoredSession(runSession, result)
            }
            jobs.remove(runSession)
            statusBySession.remove(runSession)
            // 1.0.46 — 생성이 끝나는 순간에도 이 대화방 updatedAt 을 지금 시각으로 갱신해 맨 위를 유지한다
            app.sessionStore.touch(runSession, System.currentTimeMillis())
            if (MediaChatPolicy.shouldUpdateVisibleState(runSession, sessionId)) {
                _running.value = false
                _status.value = ""
            }
        }
        jobs[runSession] = newJob
        job = newJob
        newJob.start()
    }

    fun stop() {
        // 1.0.61 — 지금 보고 있는 방의 생성만 중지한다 (다른 방의 백그라운드 작업은 건드리지 않는다)
        val sid = sessionId ?: return
        jobs[sid]?.cancel(CancellationException("사용자가 중지함"))
    }

    fun clear() {
        if (_running.value) return
        _messages.value = emptyList()
        sessionId = null
        _activeSessionId.value = null
    }
}
