package com.nexus.agent.ai

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.nexus.agent.NexusApp
import com.nexus.agent.data.LocalModelStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.0.40 — 태블릿 온디바이스 로컬 AI (100% 오프라인).
 * 1.0.52 — 추론은 별도 프로세스의 [LocalAiService] 가 한다. 엔진이 죽어도 이 앱은 꺼지지 않는다.
 *
 *  - 엔진이 죽으면 메모리를 덜 쓰는 설정으로 한 번만 다시 시도하고, 그래도 안 되면 이유를 알려 준다.
 *  - [IDLE_UNLOAD_MS] 동안 쓰지 않으면 연결을 끊어 모델 메모리를 돌려준다.
 */
class LocalLlmClient(private val app: NexusApp) : LlmClient {

    private sealed interface Event {
        class Delta(val text: String) : Event
        object Done : Event
        class Error(val why: String) : Event
        object Died : Event
    }

    private class EngineDied : Exception()

    private inner class Link : ServiceConnection {
        val ready = CompletableDeferred<Messenger?>()
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { ready.complete(binder?.let { Messenger(it) }) }
        override fun onServiceDisconnected(name: ComponentName?) = died()
        override fun onBindingDied(name: ComponentName?) = died()
        override fun onNullBinding(name: ComponentName?) = died()
        private fun died() {
            ready.complete(null)
            if (link === this) events?.trySend(Event.Died)
        }
    }

    private val mutex = Mutex()
    private val ids = AtomicInteger(0)
    /** 한 번 엔진이 죽은 모델 — 다음부터 처음부터 가벼운 설정으로 연다 */
    private val fragile: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile private var link: Link? = null
    @Volatile private var events: Channel<Event>? = null
    @Volatile private var currentId = -1
    @Volatile private var idleJob: Job? = null

    private val replies by lazy {
        Messenger(Handler(Looper.getMainLooper()) { m ->
            if (m.arg1 == currentId) {
                val text = m.data?.getString(LocalAiService.KEY_TEXT).orEmpty()
                when (m.what) {
                    LocalAiService.MSG_DELTA -> events?.trySend(Event.Delta(text))
                    LocalAiService.MSG_DONE -> events?.trySend(Event.Done)
                    LocalAiService.MSG_ERROR -> events?.trySend(Event.Error(text))
                }
            }
            true
        })
    }

    /** 지금 설정에 실행 가능한 온디바이스 모델이 있는지 */
    fun isReady(): Boolean =
        app.localModels.resolveReadyFile(app.settings.localModelPath, app.settings.localModelName) != null

    override suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String {
        val sb = StringBuilder()
        return run(model, req, onReset = { sb.setLength(0) }) { d -> sb.append(d); req.onPartial?.invoke(sb.toString()) }
    }

    override suspend fun stream(p: Provider, key: String?, model: String, req: LlmRequest, onDelta: suspend (String) -> Unit): String =
        run(model, req, onReset = {}, onDelta = onDelta)

    private suspend fun run(model: String, req: LlmRequest, onReset: () -> Unit, onDelta: suspend (String) -> Unit): String = withContext(Dispatchers.IO) {
        val file = resolveModelFile(model) ?: throw LlmException(ErrType.NO_KEY, MISSING_MODEL_MESSAGE)
        val problem = LocalModelStore.validateModel(file.absolutePath, file.length()) ?: LocalPrompt.headProblem(headOf(file), file.name)
        if (problem != null) throw LlmException(ErrType.NO_KEY, problem)
        if (LocalPrompt.usesLiteRt(file.name) && !Process.is64Bit()) throw LlmException(ErrType.NO_KEY, "이 기기(32비트)에서는 이 모델을 실행할 수 없어요. .task 모델을 써 주세요.")

        mutex.withLock {
            idleJob?.cancel()
            try {
                val path = file.absolutePath
                var emitted = 0
                val emit: suspend (String) -> Unit = { emitted += it.length; onDelta(it) }
                val wasFragile = path in fragile
                val raw = try {
                    once(file, req, safe = wasFragile, emit)
                } catch (e: EngineDied) {
                    unbind()
                    fragile += path
                    // 이미 보여 준 글이 있거나 가벼운 설정으로도 죽었으면 되풀이하지 않는다
                    if (emitted > 0 || wasFragile) throw LlmException(ErrType.SERVER, CRASHED_MESSAGE)
                    onReset()
                    try { once(file, req, safe = true, emit) } catch (e2: EngineDied) { unbind(); throw LlmException(ErrType.SERVER, CRASHED_MESSAGE) }
                }
                val out = cleanModelText(raw).trim()
                if (out.isBlank()) throw LlmException(ErrType.EMPTY, "온디바이스 모델 응답이 비어 있음")
                out
            } finally {
                scheduleUnload()
            }
        }
    }

    private suspend fun once(file: File, req: LlmRequest, safe: Boolean, onDelta: suspend (String) -> Unit): String {
        val id = ids.incrementAndGet()
        val ch = Channel<Event>(Channel.UNLIMITED)
        events = ch
        currentId = id
        var finished = false
        var target: Messenger? = null
        try {
            if (link == null) checkMemory(file)
            target = connect()
            val msg = Message.obtain(null, LocalAiService.MSG_GENERATE, id, 0)
            msg.replyTo = replies
            msg.data = Bundle().apply {
                putString(LocalAiService.KEY_PATH, file.absolutePath)
                // 프로세스 사이로 한 번에 보낼 수 있는 양을 넘지 않게 자른다 (모델 한도는 서비스가 다시 맞춘다)
                putString(LocalAiService.KEY_SYSTEM, req.system.take(20_000))
                putString(LocalAiService.KEY_USER, req.user.takeLast(20_000) + if (req.json) "\n\n" + JSON_ONLY_SUFFIX else "")
                putDouble(LocalAiService.KEY_TEMPERATURE, req.temperature)
                putBoolean(LocalAiService.KEY_SAFE, safe)
            }
            runCatching { target.send(msg) }.onFailure { throw EngineDied() }
            val sb = StringBuilder()
            while (true) {
                when (val e = ch.receive()) {
                    is Event.Delta -> { sb.append(e.text); onDelta(e.text) }
                    is Event.Done -> { finished = true; return sb.toString() }
                    is Event.Error -> { finished = true; throw LlmException(ErrType.SERVER, "로컬 모델을 실행하지 못했어요: ${e.why}") }
                    is Event.Died -> { finished = true; throw EngineDied() }
                }
            }
        } finally {
            currentId = -1
            events = null
            // 사용자가 멈췄거나 시간이 지나면 만들던 답도 멈춘다
            if (!finished) runCatching { target?.send(Message.obtain(null, LocalAiService.MSG_CANCEL, id, 0)) }
        }
    }

    private suspend fun connect(): Messenger {
        val l = link ?: Link().also { fresh ->
            link = fresh
            val ok = runCatching { app.bindService(Intent(app, LocalAiService::class.java), fresh, Context.BIND_AUTO_CREATE) }.getOrDefault(false)
            if (!ok) fresh.ready.complete(null)
        }
        return withTimeoutOrNull(20_000L) { l.ready.await() } ?: throw EngineDied()
    }

    private fun unbind() {
        val l = link ?: return
        link = null
        runCatching { app.unbindService(l) }
    }

    private fun scheduleUnload() {
        idleJob = app.appScope.launch {
            delay(IDLE_UNLOAD_MS)
            if (mutex.tryLock()) try { unbind() } finally { mutex.unlock() }
        }
    }

    private fun checkMemory(file: File) {
        val mi = ActivityManager.MemoryInfo()
        app.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi) ?: return
        if (notEnoughMemory(file.length(), mi.availMem)) throw LlmException(
            ErrType.NO_KEY,
            "남은 메모리(${LocalModelStore.formatMb(mi.availMem)})가 모자라 이 모델(${LocalModelStore.formatMb(file.length())})을 열 수 없어요. 다른 앱을 닫거나 더 작은 모델을 골라 주세요.",
        )
    }

    private fun headOf(file: File): ByteArray = runCatching {
        file.inputStream().use { i -> ByteArray(16).let { b -> b.copyOf(i.read(b).coerceAtLeast(0)) } }
    }.getOrDefault(ByteArray(0))

    override suspend fun listModels(p: Provider, key: String?): List<ModelInfo> = app.localModels.modelInfos()

    /** 모델 ID(파일 이름) → 설정에 저장된 경로 → 설치된 첫 파일 순으로 실제 파일을 찾는다. */
    private fun resolveModelFile(model: String): File? {
        app.localModels.findInstalled(model)?.let { return it }
        val p = app.settings.localModelPath.trim()
        if (p.isNotEmpty()) {
            val f = File(p)
            if (f.isFile && LocalModelStore.isSupportedFile(f.name)) return f
        }
        return app.localModels.findInstalled(app.settings.localModelName)
            ?: app.localModels.installedFiles().firstOrNull()
    }

    companion object {
        /** 이 시간 동안 쓰지 않으면 모델 메모리를 돌려준다 */
        const val IDLE_UNLOAD_MS = 5 * 60_000L
        const val CRASHED_MESSAGE =
            "이 로컬 모델이 태블릿에서 멈췄어요. 앱은 그대로 쓸 수 있어요. 설정 → AI 엔진 → 온디바이스 로컬 AI에서 더 작은 모델로 바꾸거나 파일을 다시 받아 주세요."

        fun notEnoughMemory(modelBytes: Long, availableBytes: Long): Boolean = availableBytes < modelBytes / 2

        /** 모델에 넣는 전체 시퀀스(입력+출력) 토큰 상한 — ekv1280 경량 .task 모델에 맞춘 값 */
        const val MAX_TOKENS = 1024
        const val MAX_TOP_K = 40

        /** 프롬프트가 너무 길면 모델이 실패하므로 앞(시스템 지침)·뒤(최신 질문)를 남기고 가운데를 줄인다. */
        const val MAX_PROMPT_CHARS = 2800

        /** 온디바이스 추론은 첫 로드·생성이 느리므로 라우터 타임아웃을 최소 4분으로 늘린다. */
        fun localTimeout(baseMs: Long, floorMs: Long = 240_000L): Long = maxOf(baseMs, floorMs)

        /** 온디바이스 모델이 없거나 잘못됐을 때 화면·라우터에 보여 줄 안내 */
        const val MISSING_MODEL_MESSAGE =
            "온디바이스 로컬 모델이 준비되지 않았습니다. 설정 → AI 엔진 → '온디바이스 로컬 AI'에서 .task 모델을 내려받거나 [파일 선택]으로 불러오세요."

        /** MediaPipe LlmInference 는 system/user 구분 없이 한 프롬프트를 받는다. */
        fun buildPrompt(system: String, user: String, json: Boolean): String {
            val sys = system.trim()
            val u = user.trim()
            val body = when {
                sys.isEmpty() -> u
                u.isEmpty() -> sys
                else -> "$sys\n\n$u"
            }
            val withJson = if (json) {
                if (body.isEmpty()) JSON_ONLY_SUFFIX.trim() else body + "\n\n" + JSON_ONLY_SUFFIX
            } else body
            return clipPrompt(withJson, MAX_PROMPT_CHARS)
        }

        /** 앞 1/3(시스템 지침)와 뒤 2/3(최신 질문·자료)를 남기고 가운데를 줄인다. */
        fun clipPrompt(prompt: String, maxChars: Int = MAX_PROMPT_CHARS): String {
            if (maxChars <= 20 || prompt.length <= maxChars) return prompt
            val head = maxChars / 3
            val tail = maxChars - head - 3
            return prompt.take(head) + "\n…\n" + prompt.takeLast(tail)
        }

        private const val JSON_ONLY_SUFFIX = "[출력 형식] 설명이나 코드 펜스 없이 유효한 JSON 객체 하나만 출력하세요."
    }
}
