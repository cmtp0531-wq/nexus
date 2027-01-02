package com.nexus.agent.ai

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** 모델에 보내는 요청 (매 단계 새로 만드는 한 번짜리 요청) */
data class LlmRequest(
    val system: String,
    val user: String,
    val imagesJpegB64: List<String> = emptyList(),
    val temperature: Double = 0.2,
    /** 1.0.25 — 조사·설명 응답이 중간에 잘리지 않게 기본 출력 토큰을 8192 로 넓혔다 */
    val maxTokens: Int = 8192,
    val json: Boolean = true,
    /** true 면 모델의 '생각' 단계를 최소로 줄여 응답을 빠르게 받는다 (Gemini thinkingLevel, gpt-oss reasoning_effort). */
    val fast: Boolean = true,
    /** 1.0.52 — true 면 응답 앞뒤 공백을 그대로 둔다 (잘린 코드를 이어 붙일 때 들여쓰기가 깨지지 않게) */
    val raw: Boolean = false,
    /** 1.0.52 — true 면 한 번에 받는 호출도 내부적으로 SSE 로 받는다. 긴 코드·보고서가 읽기 제한 시간에 끊기지 않는다 */
    val viaStream: Boolean = false,
    /** 1.0.52 — 서버가 알려 준 종료 사유(stop · length · MAX_TOKENS …). 길이 한도로 잘린 답을 이어 받기 위해 쓴다 */
    val onFinish: ((String) -> Unit)? = null,
    /** 1.0.52 — 로컬 AI 가 만드는 중인 글 전체를 화면에 바로 보여 줄 때 쓴다 */
    val onPartial: ((String) -> Unit)? = null,
    /**
     * 1.0.58 — 실제 멀티턴 대화 기록. first = "user" / "assistant" 역할, second = 내용.
     * OpenAI 호환 messages[] · Anthropic messages[] · Gemini contents[] 에 system 다음의 user/assistant 메시지로 순서대로 들어간다.
     */
    val historyTurns: List<Pair<String, String>> = emptyList(),
)

/** 1.0.52 — 종료 사유가 '출력 한도에 걸려 잘림' 인가 */
fun isTruncatedFinish(reason: String): Boolean =
    reason.trim().lowercase() in setOf("length", "max_tokens", "max_output_tokens", "model_length")

enum class ErrType { RATE_LIMIT, DAILY_LIMIT, AUTH, NOT_FOUND, BAD_REQUEST, SERVER, NETWORK, EMPTY, NO_KEY, BLOCKED }

/** 1.0.123 — 즉시 폴백해야 하는 오류(429/한도·인증·키 없음): 같은 모델을 어떤 형식으로도 재시도하지 않는다 */
fun isImmediateFallback(e: LlmException): Boolean = when (e.type) {
    ErrType.RATE_LIMIT, ErrType.DAILY_LIMIT, ErrType.AUTH, ErrType.NO_KEY -> true
    else -> false
}

class LlmException(
    val type: ErrType,
    message: String,
    val code: Int = 0,
    val retryAfterSec: Long? = null,
) : Exception(message)

private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

/** OkHttp 호출을 코루틴으로 기다린다. 코루틴이 취소되면 HTTP 호출도 끊는다. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            // 받는 사이 취소됐으면 연결이 새지 않게 닫는다
            cont.resume(response) { _, _, _ -> runCatching { response.close() } }
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

/**
 * 1.0.52 — 호출을 실행하고 [block] 이 본문을 다 읽을 때까지 기다린다. 코루틴이 취소되는 **즉시** 소켓을 끊는다.
 *
 * 예전에는 Job 이 '완료'될 때만 call.cancel() 이 불렸는데, 읽기가 끝나야 완료되므로 중지 버튼·첫 글자 시간 초과·
 * 병렬 경주에서 진 모델이 읽기 제한 시간(최대 90초)까지 붙잡고 있었다.
 */
internal suspend fun <T> Call.useCancellable(block: suspend (Response) -> T): T = coroutineScope {
    val call = this@useCancellable
    var finished = false
    val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!finished) runCatching { call.cancel() }
        }
    }
    try {
        withContext(Dispatchers.IO) { call.execute().use { block(it) } }
    } catch (e: IOException) {
        currentCoroutineContext().ensureActive()
        throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
    } finally {
        finished = true
        watcher.cancel()
    }
}

/** 1.0.52 — LLM 전용 HTTP 설정: 전체 시간 제한은 라우터가 맡고(코루틴 취소), 여기서는 조각 사이 침묵만 제한한다 */
internal fun llmHttp(base: OkHttpClient): OkHttpClient = base.newBuilder()
    .callTimeout(0, TimeUnit.MILLISECONDS)
    .readTimeout(LLM_READ_TIMEOUT_SEC, TimeUnit.SECONDS)
    .build()

/** 추론 모델은 첫 글자 전까지 오래 조용할 수 있어 넉넉히 둔다 (멈춘 모델은 라우터의 첫 글자 경주가 먼저 거른다) */
internal const val LLM_READ_TIMEOUT_SEC = 150L

/** HTTP 상태 코드와 응답 본문으로 오류 종류를 판단한다. */
fun classifyError(code: Int, body: String, retryAfterHeader: String?): LlmException {
    val lower = body.lowercase()
    val msg = extractErrorMessage(body).ifBlank { "HTTP $code" }.take(400)
    val retry = parseRetryAfter(retryAfterHeader) ?: parseRetryDelayInBody(body)
    return when {
        code == 429 || lower.contains("resource_exhausted") || lower.contains("rate limit") -> {
            val daily = listOf("per day", "perday", "daily", "rpd", "requests per day", "tokens per day", "quota exceeded for metric")
                .any { lower.contains(it) } && (retry == null || retry > 120)
            if (daily) LlmException(ErrType.DAILY_LIMIT, "하루 한도 도달: $msg", code, retry)
            else LlmException(ErrType.RATE_LIMIT, "요청 한도 도달: $msg", code, retry)
        }
        code == 401 || code == 403 -> LlmException(ErrType.AUTH, "키 인증 실패 또는 권한 없음: $msg", code)
        code == 402 -> LlmException(ErrType.DAILY_LIMIT, "크레딧 부족: $msg", code)
        // 1.0.52 — 종료된 모델을 400/410 으로 알려 주는 서버(Groq·OpenRouter·NVIDIA)도 '모델 없음'으로 본다
        code == 404 || code == 410 || (code == 400 && isMissingModelMessage(lower)) -> LlmException(ErrType.NOT_FOUND, "모델 또는 주소를 찾을 수 없음: $msg", code)
        code == 400 || code == 413 || code == 422 -> LlmException(ErrType.BAD_REQUEST, "요청 형식 오류: $msg", code)
        code >= 500 -> LlmException(ErrType.SERVER, "서버 오류 ($code): $msg", code, retry)
        else -> LlmException(ErrType.SERVER, "알 수 없는 오류 ($code): $msg", code)
    }
}

/** 400 본문이 형식 문제가 아니라 '없어진 모델 이름' 을 뜻하는가 */
internal fun isMissingModelMessage(lowerBody: String): Boolean = listOf(
    "model_decommissioned", "has been decommissioned", "model_not_found", "is not a valid model id",
    "model does not exist", "model not found", "no such model",
).any { lowerBody.contains(it) }

private fun extractErrorMessage(body: String): String = try {
    val o = JSONObject(body)
    val err = o.opt("error")
    when (err) {
        is JSONObject -> err.optString("message", err.toString())
        is String -> err
        else -> o.optString("message", o.optString("detail", body))
    }
} catch (e: Exception) {
    body
}

private fun parseRetryAfter(h: String?): Long? = h?.trim()?.toDoubleOrNull()?.toLong()

/** Gemini 의 RetryInfo("retryDelay": "31s") 나 Groq 의 "try again in 1m2.5s" 를 초로 바꾼다. */
private fun parseRetryDelayInBody(body: String): Long? {
    Regex("\"retryDelay\"\\s*:\\s*\"([0-9.]+)s\"").find(body)?.let { return it.groupValues[1].toDoubleOrNull()?.toLong() }
    Regex("try again in\\s+(?:(\\d+)h)?(?:(\\d+)m)?(?:([0-9.]+)s)?", RegexOption.IGNORE_CASE).find(body)?.let {
        val h = it.groupValues[1].toLongOrNull() ?: 0
        val m = it.groupValues[2].toLongOrNull() ?: 0
        val s = it.groupValues[3].toDoubleOrNull() ?: 0.0
        val total = h * 3600 + m * 60 + s.toLong()
        if (total > 0) return total
    }
    return null
}

/** 모델이 준 글에서 생각 과정 태그와 코드 블록 표시를 걷어낸다. */
fun cleanModelText(t: String): String = stripThinking(t).trim()

private val THINK_BLOCK = Regex("(?s)<think>.*?</think>")
private val THINKING_BLOCK = Regex("(?s)<thinking>.*?</thinking>")

/** 생각 태그만 걷고 앞뒤 공백은 그대로 둔다 */
fun stripThinking(t: String): String = t.replace(THINK_BLOCK, "").replace(THINKING_BLOCK, "")

/**
 * 1.0.52 — 스트리밍 조각에서 `<think>…</think>` 를 실시간으로 걸러 낸다 (순수 Kotlin).
 * 태그가 조각 경계에서 잘려 와도 화면·음성으로 새어 나가지 않는다. 답의 맨 앞에 나온 생각 블록만 대상으로 해서
 * 본문 중간에 태그 이름을 언급하는 글은 건드리지 않는다.
 */
class ThinkFilter {
    private val buf = StringBuilder()
    private var state = 0 // 0: 맨 앞 확인 중, 1: 생각 블록 안, 2: 본문
    private var close = ""

    fun feed(delta: String): String {
        if (state == 2) return delta
        buf.append(delta)
        while (true) {
            if (state == 0) {
                val t = buf.trimStart()
                val open = OPEN.firstOrNull { t.startsWith(it) }
                if (open != null) {
                    close = "</" + open.substring(1)
                    val rest = t.substring(open.length)
                    buf.setLength(0); buf.append(rest)
                    state = 1
                    continue
                }
                if (OPEN.any { it.startsWith(t) }) return "" // 아직 태그인지 모름
                state = 2
                return drain()
            }
            val i = buf.indexOf(close)
            if (i < 0) {
                // 닫는 태그가 조각 경계에 걸칠 수 있으니 끝부분만 남긴다
                val keep = close.length - 1
                if (buf.length > keep) buf.delete(0, buf.length - keep)
                return ""
            }
            buf.delete(0, i + close.length)
            state = 0
        }
    }

    /** 스트림이 끝났을 때 남은 글 (태그로 오해해 붙들고 있던 짧은 글) */
    fun finish(): String = if (state == 0) drain() else ""

    private fun drain(): String = buf.toString().also { buf.setLength(0) }

    private companion object {
        val OPEN = listOf("<think>", "<thinking>")
    }
}

/**
 * 1.0.47 — SSE 스트리밍 조각 해석 (순수 Kotlin · 단위 테스트 대상).
 *  - `data: {...}` 줄에서 조각 텍스트만 꺼낸다. `[DONE]` · 주석(`:`) · 빈 줄은 null.
 *  - Gemini: candidates[0].content.parts[].text (thought 조각은 건너뛴다)
 *  - OpenAI 호환(Groq·Cerebras·OpenRouter·Mistral·Anthropic 호환 등): choices[0].delta.content
 */
object SseStream {
    const val DONE = "[DONE]"

    /** SSE 줄에서 data 값만 꺼낸다. data 줄이 아니면 null, `[DONE]` 은 "[DONE]" */
    fun dataOf(line: String): String? {
        val t = line.trim()
        if (!t.startsWith("data:")) return null
        val d = t.removePrefix("data:").trim()
        return d.ifEmpty { null }
    }

    /** Gemini streamGenerateContent?alt=sse 조각에서 텍스트만 꺼낸다 */
    fun geminiDelta(data: String): String {
        if (data == DONE) return ""
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return ""
        val parts = o.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            sb.append(part.optString("text"))
        }
        return sb.toString()
    }

    /** OpenAI 호환 chat.completions stream 조각에서 delta.content 만 꺼낸다 */
    fun openAiDelta(data: String): String {
        if (data == DONE) return ""
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return ""
        val delta = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: return ""
        return when (val c = delta.opt("content")) {
            is String -> c
            is JSONArray -> (0 until c.length()).joinToString("") { i -> c.optJSONObject(i)?.optString("text").orEmpty() }
            else -> ""
        }
    }

    /** 1.0.52 — 마지막 조각의 종료 사유 (Gemini finishReason · OpenAI finish_reason). 없으면 null */
    fun finishOf(data: String): String? {
        if (data == DONE) return null
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return null
        val c = o.optJSONArray("candidates")?.optJSONObject(0) ?: o.optJSONArray("choices")?.optJSONObject(0) ?: return null
        val r = if (c.isNull("finishReason")) (if (c.isNull("finish_reason")) "" else c.optString("finish_reason")) else c.optString("finishReason")
        return r.takeIf { it.isNotBlank() }
    }

    /** 스트림 도중 서버가 보낸 error 객체(OpenRouter 등)의 메시지 */
    fun errorOf(data: String): String? {
        if (data == DONE) return null
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return null
        val err = o.optJSONObject("error") ?: return null
        return err.optString("message").ifBlank { err.toString() }
    }
}

/** 제공업체별 호출 구현 */
interface LlmClient {
    suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String
    suspend fun listModels(p: Provider, key: String?): List<ModelInfo>

    /**
     * 1.0.47 — SSE 실시간 스트리밍. 조각이 도착하는 즉시 [onDelta] 로 흘려보내고 전체 텍스트를 돌려준다.
     * 기본 구현은 한 번에 받아서 [onDelta] 한 번으로 전달한다 (스트림을 지원하지 않는 클라이언트용).
     */
    suspend fun stream(p: Provider, key: String?, model: String, req: LlmRequest, onDelta: suspend (String) -> Unit): String {
        val out = complete(p, key, model, req)
        if (out.isNotEmpty()) onDelta(out)
        return out
    }
}

// ─────────────────────────── 1.0.58 — 멀티턴 historyTurns 를 실제 메시지 배열로 조립 (순수 함수 · 단위 테스트 대상) ───────────────────────────

/**
 * 1.0.58 — historyTurns 를 user/assistant 역할로 정규화한다.
 *  - 앞의 값이 "user"/"사용자"/"human" 이면 user, 그 밖의 값(NOX·assistant·model·AI 등)은 assistant.
 *  - 빈 내용은 버리고, 연속으로 같은 역할이 오면 한 메시지로 합친다(Anthropic·Gemini 의 role 교대 요구 · API 400 방지).
 */
fun normalizeHistoryTurns(turns: List<Pair<String, String>>): List<Pair<String, String>> {
    val out = ArrayList<Pair<String, String>>()
    for ((rawRole, rawText) in turns) {
        val text = rawText.trim()
        if (text.isEmpty()) continue
        val r = rawRole.trim().lowercase()
        val role = if (r == "user" || r == "사용자" || r == "human") "user" else "assistant"
        val last = out.lastOrNull()
        if (last != null && last.first == role) out[out.size - 1] = role to (last.second + "\n\n" + text)
        else out += role to text
    }
    return out
}

/**
 * 1.0.58 — OpenAI 호환 `/chat/completions` 의 messages 배열.
 * system → (historyTurns 를 user/assistant 메시지로) → 현재 user 메시지 순서. history 의 마지막이 user 면 현재 질문과 합친다.
 */
fun openAiMessages(
    system: String, userText: String, historyTurns: List<Pair<String, String>> = emptyList(),
    mergedSystem: Boolean = false, images: List<String> = emptyList(),
): JSONArray {
    val messages = JSONArray()
    val sys = system.trim()
    if (!mergedSystem && sys.isNotEmpty()) messages.put(JSONObject().put("role", "system").put("content", sys))
    val hist = normalizeHistoryTurns(historyTurns).toMutableList()
    var current = userText
    if (hist.isNotEmpty() && hist.last().first == "user") {
        current = hist.removeAt(hist.size - 1).second + "\n\n" + current
    }
    hist.forEach { (role, text) -> messages.put(JSONObject().put("role", role).put("content", text)) }
    if (images.isEmpty()) {
        messages.put(JSONObject().put("role", "user").put("content", current))
    } else {
        val content = JSONArray().put(JSONObject().put("type", "text").put("text", current))
        images.forEach {
            content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$it")))
        }
        messages.put(JSONObject().put("role", "user").put("content", content))
    }
    return messages
}

/**
 * 1.0.58 — Gemini `generateContent` 의 contents[] 배열 (role 은 user / model).
 * historyTurns(assistant) → role "model" 로 바꾸고, 연속 같은 role 이면 parts 를 한 content 로 합친다.
 */
fun geminiContents(
    system: String, user: String, historyTurns: List<Pair<String, String>> = emptyList(),
    mergeSystem: Boolean = false, images: List<String> = emptyList(),
): JSONArray {
    class Turn(val role: String) { val texts = ArrayList<String>(); val images = ArrayList<String>() }
    val list = ArrayList<Turn>()
    fun add(role: String, text: String, imgs: List<String> = emptyList()) {
        val t = text.trim()
        if (t.isEmpty() && imgs.isEmpty()) return
        val last = list.lastOrNull()
        if (last != null && last.role == role) {
            if (t.isNotEmpty()) last.texts += t
            last.images += imgs
        } else {
            val turn = Turn(role)
            if (t.isNotEmpty()) turn.texts += t
            turn.images += imgs
            list += turn
        }
    }
    for ((role, text) in normalizeHistoryTurns(historyTurns)) add(if (role == "user") "user" else "model", text)
    val currentText = if (mergeSystem && system.isNotBlank()) system.trim() + "\n\n" + user else user
    add("user", currentText, images)
    val contents = JSONArray()
    for (turn in list) {
        val parts = JSONArray()
        turn.texts.forEach { parts.put(JSONObject().put("text", it)) }
        turn.images.forEach {
            parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", it)))
        }
        contents.put(JSONObject().put("role", turn.role).put("parts", parts))
    }
    return contents
}

/**
 * 1.0.58 — Anthropic `/v1/messages` 의 messages 배열 (system 은 최상위 필드, role 은 user/assistant 만).
 * Anthropic 은 첫 메시지가 user 여야 하므로 앞쪽의 assistant 턴은 버리고, 연속 같은 역할은 합친다.
 * (이 앱의 Anthropic 프리셋은 OpenAI 호환 주소로도 연결되지만, 네이티브 규격에도 같은 이력을 그대로 쓸 수 있게 둔다)
 */
fun anthropicMessages(historyTurns: List<Pair<String, String>>, user: String): JSONArray {
    val norm = normalizeHistoryTurns(historyTurns).toMutableList()
    val cur = user.trim()
    if (norm.isNotEmpty() && norm.last().first == "user") {
        norm[norm.size - 1] = "user" to (norm.last().second + "\n\n" + cur)
    } else if (cur.isNotEmpty()) {
        norm += "user" to cur
    }
    while (norm.isNotEmpty() && norm.first().first != "user") norm.removeAt(0)
    val arr = JSONArray()
    norm.forEach { (role, text) -> arr.put(JSONObject().put("role", role).put("content", text)) }
    return arr
}

/** 1.0.58 — Anthropic `/v1/messages` 요청 본문 (순수 함수 · 단위 테스트 대상) */
fun anthropicRequestBody(
    model: String, system: String, user: String, historyTurns: List<Pair<String, String>> = emptyList(),
    maxTokens: Int = 8192, temperature: Double = 0.2, stream: Boolean = false,
): JSONObject {
    val body = JSONObject().put("model", model).put("max_tokens", maxTokens).put("messages", anthropicMessages(historyTurns, user))
    if (system.isNotBlank()) body.put("system", system.trim())
    if (!stream) body.put("temperature", temperature)
    if (stream) body.put("stream", true)
    return body
}

/** 한 번에 보낼 수 있는 출력 토큰 상한 (거부하는 모델은 8192 → 2048 로 줄인다) */
internal const val MAX_OUTPUT_TOKENS = 32_768
private const val MAX_VARIANT_TRIES = 9
private val PARAM_HINTS = listOf("response_format", "parameter", "json", "reasoning", "stream")

/** 최종 텍스트 정리: 잘린 답은 끝 공백을 지키고(이어 붙이기용), raw 요청은 앞뒤 공백을 모두 지킨다 */
private fun finalText(raw: String, req: LlmRequest, finish: String): String {
    val t = stripThinking(raw)
    return when {
        req.raw -> t
        isTruncatedFinish(finish) -> t.trimStart()
        else -> t.trim()
    }
}

/** 두 클라이언트가 함께 쓰는 SSE 읽기: 오류 확인 → 생각 태그 거르기 → 종료 사유 전달 */
private suspend fun readSse(
    r: Response, req: LlmRequest, who: String, onDelta: suspend (String) -> Unit, deltaOf: (String) -> String,
): String {
    if (!r.isSuccessful) throw classifyError(r.code, r.body?.string().orEmpty(), r.header("Retry-After"))
    val source = r.body?.source() ?: throw LlmException(ErrType.EMPTY, "$who 스트림 본문이 비어 있음")
    val sb = StringBuilder()
    val filter = ThinkFilter()
    var finish = ""
    suspend fun emit(t: String) {
        if (t.isEmpty()) return
        sb.append(t)
        onDelta(t)
    }
    while (true) {
        currentCoroutineContext().ensureActive()
        val line = source.readUtf8Line() ?: break
        val data = SseStream.dataOf(line) ?: continue
        if (data == SseStream.DONE) break
        SseStream.errorOf(data)?.let {
            val code = runCatching { JSONObject(data).optJSONObject("error")?.optInt("code", 500) }.getOrNull() ?: 500
            throw classifyError(code, data, null)
        }
        emit(filter.feed(deltaOf(data)))
        SseStream.finishOf(data)?.let { finish = it }
    }
    emit(filter.finish())
    val out = finalText(sb.toString(), req, finish)
    if (out.isBlank()) throw LlmException(ErrType.EMPTY, "$who 스트림 응답이 비어 있음 (finish=$finish)")
    req.onFinish?.invoke(finish)
    return out
}

// ─────────────────────────── Google Gemini (네이티브 API) ───────────────────────────

class GeminiClient(baseHttp: OkHttpClient) : LlmClient {

    private val http: OkHttpClient by lazy { llmHttp(baseHttp) }

    /**
     * 요청 형식 단계. 앞쪽일수록 빠르다. 모델이 어떤 설정을 거부(400)하면 다음 단계로 내려가고,
     * 성공한 단계를 모델별로 기억해서 다음부터는 바로 그 단계로 보낸다.
     *  - thinking: null 이면 thinkingConfig 를 아예 보내지 않는다 (gemini-2.0 이하·gemma 등은 이 설정을 거부함)
     *  - dropImages: 비전이 아닌 모델이 inlineData 를 거부할 때 이미지를 빼고 텍스트만 보낸다
     */
    data class Variant(val json: Boolean, val mergeSystem: Boolean, val thinking: String?, val dropImages: Boolean = false)

    private val memo = java.util.concurrent.ConcurrentHashMap<String, Variant>()

    fun variantsFor(model: String, req: LlmRequest): List<Variant> {
        val lower = model.lowercase()
        val thinking = when {
            !req.fast || lower.contains("gemma") -> emptyList()
            // 2.5 세대: Flash 계열만 생각 끄기(budget 0)가 된다. Pro 는 끌 수 없다.
            Regex("gemini-2\\.5").containsMatchIn(lower) -> if (lower.contains("flash")) listOf("budget0") else emptyList()
            // 1.x·2.0 세대는 thinkingConfig 자체를 지원하지 않는다 (보내면 400) — 빈 왕복을 막는다
            Regex("gemini-(1\\.|2\\.0)").containsMatchIn(lower) -> emptyList()
            // 3 세대 이후와 -latest 별칭: thinkingLevel. minimal 을 못 쓰는 모델은 low 로.
            else -> listOf("minimal", "low")
        }
        val out = mutableListOf<Variant>()
        thinking.forEach { out += Variant(req.json, false, it) }
        out += Variant(req.json, false, null)
        // json 모드만 끄고 systemInstruction 은 그대로 두는 단계
        out += Variant(false, false, null)
        // 이미지 입력(inlineData)을 거부하는 모델이면 이미지를 빼고 텍스트만으로 재시도
        if (req.imagesJpegB64.isNotEmpty()) {
            out += Variant(false, false, null, dropImages = true)
        }
        // systemInstruction 마저 거부하면 user 앞에 합쳐 보낸다
        out += Variant(false, true, null, dropImages = req.imagesJpegB64.isNotEmpty())
        return out.distinct()
    }

    override suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String {
        if (key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "Gemini API 키가 없습니다")
        val modelId = model.trim()
        if (modelId.isEmpty()) throw LlmException(ErrType.BAD_REQUEST, "모델 이름이 비어 있음")
        val all = variantsFor(modelId, req)
        val memoKey = "$modelId|${req.fast}|${req.json}|img=${req.imagesJpegB64.isNotEmpty()}"
        val start = memo[memoKey]?.let { all.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        var last: LlmException? = null
        for (i in start until all.size) {
            val v = all[i]
            try {
                val out = call(p, key, modelId, req, v)
                memo[memoKey] = v
                return out
            } catch (e: LlmException) {
                // 1.0.123 — 429/한도(RATE_LIMIT·DAILY_LIMIT)는 같은 모델을 백오프 대기 후 재시도하지 않는다.
                //           형식·설정 문제(400)일 때만 더 단순한 형식으로 내려가고, 한도·인증 오류는 0ms 로 바로 올려 보낸다
                if (isImmediateFallback(e)) throw e
                if (e.type != ErrType.BAD_REQUEST) throw e
                last = e
            }
        }
        throw last ?: LlmException(ErrType.BAD_REQUEST, "요청 형식 오류")
    }

    /** 1.0.58 — Gemini 요청 본문 (contents[] 에 historyTurns 를 user/model 멀티턴 메시지로 넣는다 · 단위 테스트 대상) */
    fun bodyFor(req: LlmRequest, v: Variant): JSONObject {
        // 이미지 거부(400) 폴백에서는 inlineData 를 아예 보내지 않는다
        val images = if (v.dropImages) emptyList() else req.imagesJpegB64
        val contents = geminiContents(req.system, req.user, req.historyTurns, v.mergeSystem, images)
        val gen = JSONObject().put("temperature", req.temperature).put(
            // 생각을 줄이지 않는 요청은 생각 토큰도 이 한도에 들어가므로 여유를 준다
            "maxOutputTokens", if (v.thinking == "budget0") req.maxTokens else req.maxTokens + (if (req.fast) 1_000 else 12_000)
        )
        if (v.json) gen.put("responseMimeType", "application/json")
        when (v.thinking) {
            "budget0" -> gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            null -> {}
            else -> gen.put("thinkingConfig", JSONObject().put("thinkingLevel", v.thinking))
        }
        val body = JSONObject().put("contents", contents).put("generationConfig", gen)
        if (!v.mergeSystem) body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", req.system))))
        return body
    }

    private fun requestFor(p: Provider, key: String, model: String, req: LlmRequest, v: Variant, method: String): Request {
        val body = bodyFor(req, v)
        val modelPath = if (model.startsWith("models/")) model else "models/$model"
        return Request.Builder()
            .url("${p.baseUrl}/$modelPath:$method")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
    }

    private fun checkBlocked(o: JSONObject) {
        o.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { r -> r.isNotBlank() }?.let { r ->
            throw LlmException(ErrType.BLOCKED, "Gemini 가 요청을 차단함: $r")
        }
    }

    private suspend fun call(p: Provider, key: String, model: String, req: LlmRequest, v: Variant): String {
        val text = http.newCall(requestFor(p, key, model, req, v, "generateContent")).useCancellable { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw classifyError(r.code, t, r.header("Retry-After"))
            t
        }
        val o = runCatching { JSONObject(text) }.getOrNull() ?: throw LlmException(ErrType.EMPTY, "Gemini 응답을 해석할 수 없음")
        checkBlocked(o)
        val cand = o.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw LlmException(ErrType.EMPTY, "Gemini 응답이 비어 있음")
        val outParts = cand.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
        val sb = StringBuilder()
        for (i in 0 until outParts.length()) {
            val part = outParts.getJSONObject(i)
            if (part.optBoolean("thought", false)) continue
            sb.append(part.optString("text"))
        }
        val finish = cand.optString("finishReason")
        val out = finalText(sb.toString(), req, finish)
        if (out.isBlank()) throw LlmException(ErrType.EMPTY, "Gemini 응답이 비어 있음 (finishReason=$finish)")
        req.onFinish?.invoke(finish)
        return out
    }

    /**
     * 1.0.47 — Gemini SSE 스트리밍 (`:streamGenerateContent?alt=sse`).
     * 조각이 도착하는 즉시 [onDelta] 로 흘려보내 화면 말풍선에 1500타 수준으로 바로 타이핑된다.
     */
    override suspend fun stream(p: Provider, key: String?, model: String, req: LlmRequest, onDelta: suspend (String) -> Unit): String {
        if (key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "Gemini API 키가 없습니다")
        val modelId = model.trim()
        if (modelId.isEmpty()) throw LlmException(ErrType.BAD_REQUEST, "모델 이름이 비어 있음")
        val all = variantsFor(modelId, req)
        val memoKey = "$modelId|${req.fast}|${req.json}|img=${req.imagesJpegB64.isNotEmpty()}"
        val start = memo[memoKey]?.let { all.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        var last: LlmException? = null
        for (i in start until all.size) {
            val v = all[i]
            var emitted = false
            try {
                val out = callStream(p, key, modelId, req, v) { d -> emitted = true; onDelta(d) }
                memo[memoKey] = v
                return out
            } catch (e: LlmException) {
                // 1.0.123 — 한도(429/quota)는 재시도 없이 즉시 다음 모델로 폴백
                if (isImmediateFallback(e)) throw e
                // 조각을 이미 보냈으면 다른 형식으로 다시 보내 중복 출력하지 않는다
                if (e.type != ErrType.BAD_REQUEST || emitted) throw e
                last = e
            }
        }
        throw last ?: LlmException(ErrType.BAD_REQUEST, "요청 형식 오류")
    }

    private suspend fun callStream(
        p: Provider, key: String, model: String, req: LlmRequest, v: Variant, onDelta: suspend (String) -> Unit,
    ): String = http.newCall(requestFor(p, key, model, req, v, "streamGenerateContent?alt=sse")).useCancellable { r ->
        readSse(r, req, "Gemini", onDelta) { data ->
            runCatching { JSONObject(data) }.getOrNull()?.let { checkBlocked(it) }
            SseStream.geminiDelta(data)
        }
    }

    override suspend fun listModels(p: Provider, key: String?): List<ModelInfo> {
        if (key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "Gemini API 키가 없습니다")
        val out = mutableListOf<ModelInfo>()
        var pageToken: String? = null
        do {
            val url = "${p.baseUrl}/models?pageSize=1000" + (pageToken?.let { "&pageToken=$it" } ?: "")
            val resp = try {
                http.newCall(Request.Builder().url(url).header("x-goog-api-key", key).get().build()).await()
            } catch (e: IOException) {
                throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
            }
            resp.use {
                val text = it.body?.string().orEmpty()
                if (!it.isSuccessful) throw classifyError(it.code, text, null)
                val o = JSONObject(text)
                val arr = o.optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString().orEmpty()
                    if (!methods.contains("generateContent")) continue
                    val id = m.optString("name").removePrefix("models/")
                    val lower = id.lowercase()
                    // 이미지 생성·음성·임베딩 전용 모델은 에이전트에 맞지 않아 뺀다
                    if (listOf("embedding", "imagen", "-tts", "native-audio", "image-generation", "veo", "aqa").any { k -> lower.contains(k) }) continue
                    out += ModelInfo(
                        id = id,
                        label = m.optString("displayName", id),
                        vision = Providers.guessVision("gemini", id),
                        free = null,
                        context = m.optInt("inputTokenLimit"),
                        note = m.optString("description").take(120),
                    )
                }
                pageToken = o.optString("nextPageToken").takeIf { t -> t.isNotBlank() }
            }
        } while (pageToken != null)
        return out
    }
}

// ─────────────────────────── OpenAI 호환 API (Groq, OpenRouter, NVIDIA, Mistral, Cerebras, 직접 추가) ───────────────────────────

class OpenAiClient(baseHttp: OkHttpClient) : LlmClient {

    private val http: OkHttpClient by lazy { llmHttp(baseHttp) }

    /**
     * 요청 형식 단계: JSON 모드·추론 줄이기·system 병합·이미지 제거·temperature 생략을 모델이 거부(400)하면
     * 하나씩 빼고 내려가며, 통한 형식을 기억한다.
     *  - mergeSystem: "role":"system" 을 거부하는 모델(Gemma·일부 무료 추론 모델)을 위해 system 을 user 앞에 합친다
     *  - dropImages: vision=true 로 잘못 추정되었거나 이미지 입력을 거부하는 모델일 때 텍스트만으로 보낸다
     *  - noTemperature: temperature 를 거부하는 모델일 때 생략한다
     */
    data class Variant(
        val json: Boolean,
        val reasoning: Boolean,
        val mergeSystem: Boolean = false,
        val dropImages: Boolean = false,
        val noTemperature: Boolean = false,
        /** 1.0.25 — max_tokens 8192 를 거부(400)하는 모델을 위한 작은 토큰 폴백 */
        val smallTokens: Boolean = false,
        /** 1.0.52 — 이 모델에 보낼 출력 토큰 상한. 거부하면 8192 → 2048 로만 줄이고 나머지 설정은 유지한다 */
        val tokenCap: Int = MAX_OUTPUT_TOKENS,
    )

    /** 생각하는 데 쓴 토큰까지 출력 한도에 넣어 세는 모델인가 (한도를 빠듯하게 주면 빈 답이 온다) */
    fun isReasoning(p: Provider, model: String): Boolean {
        val m = model.trim().lowercase()
        return when (p.id) {
            "openai" -> rejectsTemperature(p, m)
            "anthropic" -> Regex("claude-(opus|sonnet|haiku|fable|mythos)-[5-9]").containsMatchIn(m)
            else -> m.contains("gpt-oss") || m.contains("deepseek-r1") || m.contains("reasoner") || m.contains("thinking") || m.contains("magistral")
        }
    }

    /** 1.0.52 — 실제로 보낼 출력 한도: 생각하는 모델에는 생각할 몫을 더 얹는다 */
    fun outputTokens(p: Provider, model: String, req: LlmRequest, cap: Int): Int {
        val room = if (!isReasoning(p, model)) 0 else if (req.fast) 2_000 else 12_000
        return (req.maxTokens + room).coerceIn(64, cap)
    }

    /** 출력 토큰 한도를 담는 매개변수 이름 */
    fun tokenParam(p: Provider): String = if (p.id == "openai") "max_completion_tokens" else "max_tokens"

    /** OpenAI 추론 모델(GPT-5 이후 · o 시리즈)은 temperature 를 받지 않는다 → 처음부터 빼서 헛된 왕복을 없앤다 */
    fun rejectsTemperature(p: Provider, model: String): Boolean =
        // Claude 4.7 이후(5.x 포함)도 temperature 를 거부한다
        p.id == "anthropic" || p.id == "openai" && Regex("^(gpt-([5-9]|\\d{2})|o\\d)").containsMatchIn(model.trim().lowercase())

    /**
     * 1.0.52 — 400 오류 문구를 보고 문제 되는 설정 **하나만** 뺀 다음 형식을 고른다. 모르는 문구면 null (순서대로 내려간다).
     * 예전에는 temperature 하나 때문에 JSON·system 까지 다 포기하고 왕복을 5번 했다.
     */
    fun repairFor(v: Variant, message: String, hasImages: Boolean): Variant? {
        val m = message.lowercase()
        return when {
            !v.noTemperature && m.contains("temperature") -> v.copy(noTemperature = true)
            v.reasoning && m.contains("reasoning") -> v.copy(reasoning = false)
            v.json && (m.contains("response_format") || m.contains("json_object") || m.contains("json mode")) -> v.copy(json = false)
            (m.contains("max_tokens") || m.contains("max_completion_tokens") || m.contains("maximum tokens") || m.contains("output tokens")) ->
                when {
                    v.tokenCap > 8192 -> v.copy(tokenCap = 8192)
                    v.tokenCap > 2048 -> v.copy(tokenCap = 2048)
                    else -> null
                }
            hasImages && !v.dropImages && (m.contains("image") || m.contains("multimodal") || m.contains("vision")) -> v.copy(dropImages = true)
            !v.mergeSystem && (m.contains("system role") || m.contains("system message") || m.contains("developer instruction")) -> v.copy(mergeSystem = true)
            else -> null
        }
    }

    /** 형식 거부(400)면 [repairFor] → 정해진 단계 순으로 낮춰 가며 보낸다 */
    private suspend fun attemptVariants(
        p: Provider, model: String, req: LlmRequest, canRetry: () -> Boolean, send: suspend (Variant) -> String,
    ): String {
        val all = variantsFor(p, model, req)
        val memoKey = "${p.id}/$model|${req.fast}|${req.json}|img=${req.imagesJpegB64.isNotEmpty()}"
        val tried = LinkedHashSet<Variant>()
        var v: Variant? = memo[memoKey] ?: all.first()
        var last: LlmException? = null
        while (v != null && tried.size < MAX_VARIANT_TRIES) {
            val cur = v
            tried += cur
            try {
                val out = send(cur)
                memo[memoKey] = cur
                return out
            } catch (e: LlmException) {
                // 1.0.123 — 429/한도 오류는 어떤 형식 변형으로도 재시도하지 않고 즉시 올려 보낸다 (라우터가 0ms 쿨다운 마킹 후 다음 모델로 폴백)
                if (isImmediateFallback(e)) throw e
                val m = e.message.orEmpty().lowercase()
                val paramProblem = e.type == ErrType.BAD_REQUEST ||
                    (e.type == ErrType.NOT_FOUND && PARAM_HINTS.any { m.contains(it) })
                if (!paramProblem || !canRetry()) throw e
                last = e
                v = repairFor(cur, m, req.imagesJpegB64.isNotEmpty())?.takeIf { it !in tried }
                    ?: all.firstOrNull { it !in tried && all.indexOf(it) > all.indexOf(cur) }
            }
        }
        throw last ?: LlmException(ErrType.BAD_REQUEST, "요청 형식 오류")
    }

    private val memo = java.util.concurrent.ConcurrentHashMap<String, Variant>()

    /** 생각(추론) 단계를 줄이는 매개변수. 지원하는 모델에만 붙인다. */
    fun reasoningParams(p: Provider, model: String): Map<String, Any>? {
        val lower = model.lowercase()
        return when {
            p.id == "openrouter" -> mapOf("reasoning" to JSONObject().put("effort", "low"))
            p.id == "openai" && isReasoning(p, model) -> mapOf("reasoning_effort" to "low")
            lower.contains("gpt-oss") -> mapOf("reasoning_effort" to "low")
            p.id == "groq" && lower.contains("qwen3") -> mapOf("reasoning_effort" to "none")
            else -> null
        }
    }

    fun variantsFor(p: Provider, model: String, req: LlmRequest): List<Variant> {
        val r = req.fast && reasoningParams(p, model) != null
        val noTemp = rejectsTemperature(p, model)
        val img = req.imagesJpegB64.isNotEmpty()
        val out = mutableListOf<Variant>()
        // 1) 기본 (json 모드 + 추론 줄이기)
        out += Variant(req.json, r, noTemperature = noTemp)
        if (img) {
            // 2) 이미지가 원인이라면 json 모드는 유지한 채 이미지만 빼 본다
            out += Variant(req.json, r, dropImages = true, noTemperature = noTemp)
        }
        // 3) 추론 줄이기 설정 제거
        if (r) out += Variant(req.json, false, dropImages = img, noTemperature = noTemp)
        // 4) json(response_format) 모드 끔
        out += Variant(false, false, dropImages = img, noTemperature = noTemp)
        // 5) system 메시지 거부 대응: user 앞에 합침
        out += Variant(false, false, mergeSystem = true, dropImages = img, noTemperature = noTemp)
        // 6) temperature 거부 대응: 생략
        out += Variant(false, false, mergeSystem = true, dropImages = img, noTemperature = true)
        // 7) 1.0.25 — 큰 max_tokens(8192)를 거부하는 모델 대응: 2048 로 낮춰 다시 보낸다
        if (req.maxTokens > 2048) out += Variant(false, false, mergeSystem = true, dropImages = img, noTemperature = true, smallTokens = true)
        // 이미지가 없을 때도 json 만 끄고 system 은 유지하는 단계는 위 4번에 포함된다
        return out.distinct()
    }

    override suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String {
        if (p.needsKey && key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "${p.name} API 키가 없습니다")
        val modelId = model.trim()
        if (modelId.isEmpty()) throw LlmException(ErrType.BAD_REQUEST, "모델 이름이 비어 있음")
        return attemptVariants(p, modelId, req, canRetry = { true }) { v -> call(p, key, modelId, req, v) }
    }

    /** 1.0.58 — OpenAI 호환 요청 본문 (messages[] 에 historyTurns 를 user/assistant 멀티턴 메시지로 넣는다 · 단위 테스트 대상) */
    fun bodyFor(p: Provider, model: String, req: LlmRequest, v: Variant, stream: Boolean): JSONObject {
        val sys = req.system.trim()
        val merged = v.mergeSystem || sys.isEmpty()
        val userText = if (merged && sys.isNotEmpty()) sys + "\n\n" + req.user else req.user
        val images = if (v.dropImages) emptyList() else req.imagesJpegB64
        val messages = openAiMessages(sys, userText, req.historyTurns, merged, images)
        val cap = if (v.smallTokens) minOf(v.tokenCap, 2048) else v.tokenCap
        val body = JSONObject().put("model", model).put("messages", messages)
            // 1.0.52 — OpenAI 직접 연결은 max_tokens 를 거부하는 모델(GPT-5 이후·o 시리즈)이 있어 새 이름으로 보낸다
            .put(tokenParam(p), outputTokens(p, model, req, cap))
        if (stream) body.put("stream", true)
        if (!v.noTemperature) body.put("temperature", req.temperature.coerceIn(0.0, 1.0))
        if (v.json) body.put("response_format", JSONObject().put("type", "json_object"))
        if (v.reasoning) reasoningParams(p, model)?.forEach { (k, value) -> body.put(k, value) }
        return body
    }

    private fun requestFor(p: Provider, key: String?, model: String, req: LlmRequest, v: Variant, stream: Boolean): Request {
        val body = bodyFor(p, model, req, v, stream)
        val rb = Request.Builder()
            .url("${p.baseUrl.trim().trimEnd('/')}/chat/completions")
            .post(body.toString().toRequestBody(JSON_TYPE))
        if (stream) rb.header("Accept", "text/event-stream")
        if (!key.isNullOrBlank()) rb.header("Authorization", "Bearer ${key.trim()}")
        // 빈 이름·빈 값 헤더는 OkHttp 가 예외를 내므로 걸러 낸다
        p.extraHeaders.forEach { (hk, hv) -> if (hk.isNotBlank() && hv.isNotBlank()) rb.header(hk.trim(), hv.trim()) }
        return rb.build()
    }

    private suspend fun call(p: Provider, key: String?, model: String, req: LlmRequest, v: Variant): String {
        val text = http.newCall(requestFor(p, key, model, req, v, stream = false)).useCancellable { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw classifyError(r.code, t, r.header("Retry-After"))
            t
        }
        val o = try { JSONObject(text) } catch (e: Exception) {
            throw LlmException(ErrType.EMPTY, "응답을 해석할 수 없음: ${text.take(200)}")
        }
        // OpenRouter 는 200 응답 안에 error 를 넣어 보내기도 한다
        o.optJSONObject("error")?.let { err -> throw classifyError(err.optInt("code", 500), o.toString(), null) }
        val choice = o.optJSONArray("choices")?.optJSONObject(0)
            ?: throw LlmException(ErrType.EMPTY, "응답에 choices 가 없음")
        val msg = choice.optJSONObject("message") ?: JSONObject()
        val content = when (val c = msg.opt("content")) {
            is String -> c
            is JSONArray -> (0 until c.length()).joinToString("") { i -> c.optJSONObject(i)?.optString("text").orEmpty() }
            else -> ""
        }
        val finish = if (choice.isNull("finish_reason")) "" else choice.optString("finish_reason")
        val out = finalText(content, req, finish)
        if (out.isBlank()) throw LlmException(ErrType.EMPTY, "모델 응답이 비어 있음 (finish_reason=$finish)")
        req.onFinish?.invoke(finish)
        return out
    }

    /**
     * 1.0.47 — OpenAI 호환 SSE 스트리밍 (`stream: true`).
     * Groq·Cerebras·OpenAI·OpenRouter·Mistral·Anthropic 호환 주소 모두 이 경로로 1500타 수준 실시간 출력을 한다.
     */
    override suspend fun stream(p: Provider, key: String?, model: String, req: LlmRequest, onDelta: suspend (String) -> Unit): String {
        if (p.needsKey && key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "${p.name} API 키가 없습니다")
        val modelId = model.trim()
        if (modelId.isEmpty()) throw LlmException(ErrType.BAD_REQUEST, "모델 이름이 비어 있음")
        var emitted = false
        // 조각을 이미 보냈으면 다른 형식으로 다시 보내 중복 출력하지 않는다
        return attemptVariants(p, modelId, req, canRetry = { !emitted }) { v ->
            callStream(p, key, modelId, req, v) { d -> emitted = true; onDelta(d) }
        }
    }

    private suspend fun callStream(
        p: Provider, key: String?, model: String, req: LlmRequest, v: Variant, onDelta: suspend (String) -> Unit,
    ): String = http.newCall(requestFor(p, key, model, req, v, stream = true)).useCancellable { r ->
        readSse(r, req, "모델", onDelta) { data -> SseStream.openAiDelta(data) }
    }

    override suspend fun listModels(p: Provider, key: String?): List<ModelInfo> {
        // 1.0.70 — Cloudflare Workers AI 의 OpenAI 호환 경로 `/ai/v1` 은 GET /models 를 지원하지 않는다(405 · code 7001).
        //          공식 모델 검색 API `/ai/models/search` 로 불러온다.
        if (CloudflareModelsApi.isCloudflare(p)) return listCloudflareModels(p, key)
        val rb = Request.Builder().url("${p.baseUrl.trimEnd('/')}/models").get()
        if (!key.isNullOrBlank()) rb.header("Authorization", "Bearer $key")
        // Anthropic 의 /v1/models 는 x-api-key 헤더와 anthropic-version 이 필요하다
        if (p.id == "anthropic" && !key.isNullOrBlank()) {
            rb.header("x-api-key", key.trim())
            rb.header("anthropic-version", p.extraHeaders["anthropic-version"] ?: "2023-06-01")
        }
        val resp = try {
            http.newCall(rb.build()).await()
        } catch (e: IOException) {
            throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
        }
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw classifyError(it.code, text, null)
            val root = JSONObject(text)
            val arr = root.optJSONArray("data") ?: root.optJSONArray("models") ?: JSONArray()
            val out = mutableListOf<ModelInfo>()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val id = m.optString("id").ifBlank { m.optString("name") }
                if (id.isBlank()) continue
                val lower = id.lowercase()
                if (listOf("whisper", "embed", "tts", "guard", "rerank", "moderation", "playai", "orpheus", "dall-e", "flux", "stable-diffusion")
                        .any { k -> lower.contains(k) }) continue
                // OpenRouter 는 가격과 입력 형식을 알려 준다
                val pricing = m.optJSONObject("pricing")
                val free = when {
                    lower.endsWith(":free") || lower == "openrouter/free" -> true
                    pricing != null -> pricing.optString("prompt") == "0" && pricing.optString("completion") == "0"
                    else -> null
                }
                val modalities = m.optJSONObject("architecture")?.optJSONArray("input_modalities")?.toString()
                val vision = modalities?.contains("image") ?: Providers.guessVision(p.id, id)
                out += ModelInfo(
                    id = id,
                    label = m.optString("display_name").ifBlank { m.optString("name") }.ifBlank { id },
                    vision = vision,
                    free = free,
                    context = m.optInt("context_length", m.optInt("context_window", 0)),
                )
            }
            return out.sortedWith(compareByDescending<ModelInfo> { it.free == true }.thenBy { it.id })
        }
    }

    /**
     * 1.0.70 — Cloudflare Workers AI 모델 목록.
     * `GET …/accounts/{account_id}/ai/models/search?task=Text%20Generation&per_page=100` 을 페이지 단위로 받아
     * `@cf/...` 모델을 [ModelInfo] 로 돌려준다. 짧은 페이지(또는 빈 페이지)가 오면 멈춘다.
     */
    private suspend fun listCloudflareModels(p: Provider, key: String?): List<ModelInfo> {
        if (key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "Cloudflare API 토큰이 없습니다")
        if (p.baseUrl.contains(Providers.CLOUDFLARE_ACCOUNT_PLACEHOLDER)) {
            throw LlmException(ErrType.BAD_REQUEST, "Cloudflare 계정 ID를 먼저 입력해야 최신 목록을 불러올 수 있습니다")
        }
        val collected = LinkedHashMap<String, ModelInfo>()
        var page = 1
        while (page <= CloudflareModelsApi.MAX_PAGES) {
            val url = CloudflareModelsApi.searchUrl(p.baseUrl, page)
            val rb = Request.Builder().url(url)
                .header("Authorization", "Bearer ${key.trim()}")
                .get()
            val resp = try {
                http.newCall(rb.build()).await()
            } catch (e: IOException) {
                throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
            }
            var rawCount = 0
            resp.use {
                val text = it.body?.string().orEmpty()
                if (!it.isSuccessful) throw classifyError(it.code, text, null)
                if (CloudflareModelsApi.isErrorResponse(text)) {
                    val detail = CloudflareModelsApi.errorMessage(text).orEmpty().ifBlank { text.take(200) }
                    throw LlmException(ErrType.SERVER, "Cloudflare 모델 목록 오류: $detail")
                }
                rawCount = CloudflareModelsApi.resultCount(text)
                CloudflareModelsApi.parseSearchResponse(text, p.defaultModels).forEach { m ->
                    if (!collected.containsKey(m.id)) collected[m.id] = m
                }
            }
            if (rawCount < CloudflareModelsApi.PER_PAGE) break
            page++
        }
        return collected.values.sortedWith(compareByDescending<ModelInfo> { it.free == true }.thenBy { it.label })
    }
}
