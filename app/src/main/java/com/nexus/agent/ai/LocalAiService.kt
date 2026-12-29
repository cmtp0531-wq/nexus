package com.nexus.agent.ai

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

/**
 * 1.0.52 — 로컬 AI 를 **별도 프로세스(:localai)** 에서 돌리는 서비스.
 *
 * 로컬 모델 엔진은 C++ 이라, 안에서 죽거나 메모리가 모자라 OS 가 끝내면 try/catch 로 막을 수 없다.
 * 앱과 같은 프로세스에서 돌리면 "NOX에 버그가 있어 앱을 종료했습니다" 가 뜨며 앱 전체가 꺼진다.
 * 여기서 죽으면 이 프로세스만 끝나고, 앱은 연결이 끊긴 것을 보고 다시 시도하거나 이유를 알려 준다.
 *
 *  - `.litertlm`(Gemma 4 등) → LiteRT-LM · `.task`/`.bin` → MediaPipe
 */
class LocalAiService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val cancelled: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    @Volatile private var activeId = -1
    @Volatile private var stopActive: (() -> Unit)? = null

    private var liteRt: Engine? = null
    private var mediaPipe: LlmInference? = null
    private var loadedKey = ""

    private val messenger by lazy {
        Messenger(Handler(Looper.getMainLooper()) { m ->
            when (m.what) {
                MSG_GENERATE -> {
                    val data = Bundle(m.data)
                    val reply = m.replyTo
                    val id = m.arg1
                    worker.execute { generate(id, data, reply) }
                }
                MSG_CANCEL -> {
                    cancelled += m.arg1
                    if (activeId == m.arg1) runCatching { stopActive?.invoke() }
                }
            }
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        super.onDestroy()
        // 수 GB 모델 메모리를 확실히 돌려주는 방법은 이 전용 프로세스를 끝내는 것이다 (앱 프로세스가 아니다)
        Process.killProcess(Process.myPid())
    }

    private fun send(to: Messenger?, what: Int, id: Int, text: String = "") {
        runCatching { to?.send(Message.obtain(null, what, id, 0).apply { data = Bundle().apply { putString(KEY_TEXT, text) } }) }
    }

    private fun generate(id: Int, d: Bundle, reply: Messenger?) {
        if (cancelled.remove(id)) return
        activeId = id
        try {
            val file = File(d.getString(KEY_PATH).orEmpty())
            val limits = LocalPrompt.limits(file.name, d.getBoolean(KEY_SAFE))
            val system = d.getString(KEY_SYSTEM).orEmpty()
            val user = d.getString(KEY_USER).orEmpty()
            val temperature = d.getDouble(KEY_TEMPERATURE, 0.7)
            if (LocalPrompt.usesLiteRt(file.name)) runLiteRt(id, file, limits, system, user, temperature, reply)
            else runMediaPipe(id, file, limits, system, user, temperature, reply)
            send(reply, MSG_DONE, id)
        } catch (t: Throwable) {
            Log.w("NoxLocalAi", "generate failed", t)
            send(reply, MSG_ERROR, id, (t.cause?.message ?: t.message ?: t.javaClass.simpleName).take(300))
        } finally {
            stopActive = null
            activeId = -1
            cancelled.remove(id)
        }
    }

    private fun closeEngines() {
        runCatching { liteRt?.close() }
        runCatching { mediaPipe?.close() }
        liteRt = null
        mediaPipe = null
        loadedKey = ""
    }

    private fun runLiteRt(id: Int, file: File, limits: LocalPrompt.Limits, system: String, user: String, temperature: Double, reply: Messenger?) {
        val key = "${file.absolutePath}#${limits.total}"
        if (loadedKey != key || liteRt == null) {
            closeEngines()
            // GPU 드라이버 문제를 피하려고 CPU 로 돌린다
            val e = Engine(EngineConfig(modelPath = file.absolutePath, backend = Backend.CPU(), maxNumTokens = limits.total, cacheDir = cacheDir.absolutePath))
            try { e.initialize() } catch (t: Throwable) { runCatching { e.close() }; throw t }
            liteRt = e
            loadedKey = key
        }
        val (sys, usr) = LocalPrompt.fit(system, user, limits.input)
        // 1.0.93 — LiteRT-LM 0.19.1 의 SamplerConfig(topK, topP, temperature, seed)에는 repeatPenalty 가 없다.
        //          지원되지 않는 파라미터를 억지로 넣지 않고, 프롬프트 지침·빈 약속 가드·문맥 압축으로 반복을 억제한다.
        val config = ConversationConfig(
            systemInstruction = sys.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
            samplerConfig = SamplerConfig(topK = LocalLlmClient.MAX_TOP_K, topP = 0.95, temperature = temperature),
        )
        liteRt!!.createConversation(config).use { conv ->
            val finished = CountDownLatch(1)
            var error: Throwable? = null
            var stopped = false
            var used = 0
            stopActive = { stopped = true; conv.cancelProcess() }
            conv.sendMessageAsync(usr, object : MessageCallback {
                override fun onMessage(message: com.google.ai.edge.litertlm.Message) {
                    val piece = message.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    if (piece.isEmpty() || stopped) return
                    send(reply, MSG_DELTA, id, piece)
                    used += LocalPrompt.estimateTokens(piece)
                    if (used > limits.output) { stopped = true; runCatching { conv.cancelProcess() } }
                }
                override fun onDone() { finished.countDown() }
                override fun onError(throwable: Throwable) { if (!stopped) error = throwable; finished.countDown() }
            })
            finished.await()
            error?.let { throw it }
        }
    }

    private fun runMediaPipe(id: Int, file: File, limits: LocalPrompt.Limits, system: String, user: String, temperature: Double, reply: Messenger?) {
        val path = file.absolutePath
        val key = "$path#${limits.total}"
        if (loadedKey != key || mediaPipe == null) {
            closeEngines()
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(path)
                .setMaxTokens(limits.total)
                .setMaxTopK(LocalLlmClient.MAX_TOP_K)
                .build()
            mediaPipe = LlmInference.createFromOptions(this, options)
            loadedKey = key
        }
        val llm = mediaPipe!!
        val (sys, usr) = LocalPrompt.fit(system, user, limits.input)
        val options = LlmInferenceSession.LlmInferenceSessionOptions.builder()
            .setTopK(LocalLlmClient.MAX_TOP_K).setTemperature(temperature.toFloat()).build()
        LlmInferenceSession.createFromOptions(llm, options).use { session ->
            // 어림값이 아니라 모델의 실제 토큰 수로 한 번 더 맞춘다. 한도를 넘기면 엔진이 실패한다
            var prompt = LocalLlmClient.buildPrompt(sys, usr, json = false)
            repeat(6) {
                val n = session.sizeInTokens(prompt)
                if (n > limits.input && prompt.length > 80) {
                    prompt = LocalLlmClient.clipPrompt(prompt, (prompt.length.toLong() * limits.input / n * 9 / 10).toInt().coerceAtLeast(60))
                }
            }
            session.addQueryChunk(prompt)
            stopActive = { session.cancelGenerateResponseAsync() }
            session.generateResponseAsync { piece, _ -> if (!piece.isNullOrEmpty()) send(reply, MSG_DELTA, id, piece) }.get()
        }
    }

    companion object {
        const val MSG_GENERATE = 1
        const val MSG_CANCEL = 2
        const val MSG_DELTA = 3
        const val MSG_DONE = 4
        const val MSG_ERROR = 5
        const val KEY_TEXT = "text"
        const val KEY_PATH = "path"
        const val KEY_SYSTEM = "system"
        const val KEY_USER = "user"
        const val KEY_TEMPERATURE = "temperature"
        const val KEY_SAFE = "safe"
    }
}

/** 1.0.52 — 로컬 모델에 넣을 글의 길이를 정하는 순수 로직 */
object LocalPrompt {
    data class Limits(val total: Int, val output: Int) { val input: Int get() = total - output - 16 }

    fun usesLiteRt(fileName: String): Boolean = fileName.trim().lowercase().endsWith(".litertlm")

    /** 모델이 한 번에 다루는 토큰(입력+출력). `.task` 는 파일 이름의 ekv 값이 상한이다. [safe] 면 한 번 죽은 뒤라 메모리를 덜 쓴다 */
    fun limits(fileName: String, safe: Boolean = false): Limits {
        if (usesLiteRt(fileName)) return if (safe) Limits(2048, 640) else Limits(4096, 1280)
        val cache = Regex("ekv(\\d{3,5})").find(fileName.lowercase())?.groupValues?.get(1)?.toIntOrNull() ?: LocalLlmClient.MAX_TOKENS
        val total = cache.coerceIn(512, 4096).let { if (safe) (it / 2).coerceAtLeast(512) else it }
        return Limits(total, total * 2 / 5)
    }

    /** 넉넉하게 잡은 토큰 수. 경량 모델은 한글 한 글자를 한두 토큰으로 쪼갠다 */
    fun estimateTokens(text: String): Int {
        var half = 0
        for (c in text) half += if (c.code < 128) 1 else 3
        return (half + 1) / 2
    }

    /** 뒤쪽(최신 내용)을 남기며 [limit] 토큰 안으로 줄인다 */
    fun keepTail(text: String, limit: Int): String {
        if (estimateTokens(text) <= limit) return text
        var i = text.length
        var half = 0
        while (i > 0) {
            half += if (text[i - 1].code < 128) 1 else 3
            if (half > limit * 2) break
            i--
        }
        return text.substring(i)
    }

    private fun keepHead(text: String, limit: Int): String = keepTail(text.reversed(), limit).reversed()

    /**
     * 시스템 지침은 최대 1/3, 나머지는 사용자 글(최신 질문·직전 맥락이 맨 뒤)에 준다.
     * 1.0.93 — system 이 커도 user 예산을 최소 2/3 확보하고, user 는 뒤쪽(최신 요청)을 남겨 자르지 않는다.
     */
    fun fit(system: String, user: String, inputLimit: Int): Pair<String, String> {
        val limit = inputLimit.coerceAtLeast(64)
        val sysBudget = minOf(limit / 3, (limit - 64).coerceAtLeast(0))
        val sys = keepHead(system.trim(), sysBudget)
        val userBudget = (limit - estimateTokens(sys)).coerceAtLeast(32)
        return sys to keepTail(user.trim(), userBudget)
    }

    /** 내려받다 만 안내 페이지·포인터 파일처럼 모델이 아닌 것을 엔진에 넣지 않는다. 문제 없으면 null */
    fun headProblem(head: ByteArray, fileName: String): String? {
        val text = String(head, Charsets.ISO_8859_1).trimStart()
        return when {
            text.startsWith("<") || text.startsWith("{") || text.startsWith("version https") ->
                "모델 파일이 아니라 안내 페이지가 저장돼 있어요. 삭제한 뒤 다시 받아 주세요."
            usesLiteRt(fileName) && head.size >= 8 && !text.startsWith("LITERTLM") ->
                "모델 파일이 깨졌거나 형식이 달라요. 삭제한 뒤 다시 받아 주세요."
            else -> null
        }
    }
}
