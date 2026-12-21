package com.nexus.agent.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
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
)

enum class ErrType { RATE_LIMIT, DAILY_LIMIT, AUTH, NOT_FOUND, BAD_REQUEST, SERVER, NETWORK, EMPTY, NO_KEY, BLOCKED }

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
            cont.resume(response)
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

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
        code == 404 -> LlmException(ErrType.NOT_FOUND, "모델 또는 주소를 찾을 수 없음: $msg", code)
        code == 400 || code == 413 || code == 422 -> LlmException(ErrType.BAD_REQUEST, "요청 형식 오류: $msg", code)
        code >= 500 -> LlmException(ErrType.SERVER, "서버 오류 ($code): $msg", code, retry)
        else -> LlmException(ErrType.SERVER, "알 수 없는 오류 ($code): $msg", code)
    }
}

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
fun cleanModelText(t: String): String =
    t.replace(Regex("(?s)<think>.*?</think>"), "")
        .replace(Regex("(?s)<thinking>.*?</thinking>"), "")
        .trim()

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

// ─────────────────────────── Google Gemini (네이티브 API) ───────────────────────────

class GeminiClient(private val http: OkHttpClient) : LlmClient {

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
                // 형식·설정 문제(400)일 때만 더 단순한 형식으로 내려간다. 한도·인증 오류는 바로 위로 올린다.
                if (e.type != ErrType.BAD_REQUEST) throw e
                last = e
            }
        }
        throw last ?: LlmException(ErrType.BAD_REQUEST, "요청 형식 오류")
    }

    private suspend fun call(p: Provider, key: String, model: String, req: LlmRequest, v: Variant): String {
        val json = v.json
        val mergeSystem = v.mergeSystem
        val parts = JSONArray()
        parts.put(JSONObject().put("text", if (mergeSystem) req.system + "\n\n" + req.user else req.user))
        // 이미지 거부(400) 폴백에서는 inlineData 를 아예 보내지 않는다
        if (!v.dropImages) req.imagesJpegB64.forEach {
            parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", it)))
        }
        val gen = JSONObject()
            .put("temperature", req.temperature)
            .put("maxOutputTokens", req.maxTokens)
        if (json) gen.put("responseMimeType", "application/json")
        when (v.thinking) {
            "budget0" -> gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            null -> {}
            else -> gen.put("thinkingConfig", JSONObject().put("thinkingLevel", v.thinking))
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", gen)
        if (!mergeSystem) {
            body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", req.system))))
        }
        val modelPath = if (model.startsWith("models/")) model else "models/$model"
        val request = Request.Builder()
            .url("${p.baseUrl}/$modelPath:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()

        val resp = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
        }
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw classifyError(it.code, text, it.header("Retry-After"))
            val o = JSONObject(text)
            o.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { r -> r.isNotBlank() }?.let { r ->
                throw LlmException(ErrType.BLOCKED, "Gemini 가 요청을 차단함: $r")
            }
            val cand = o.optJSONArray("candidates")?.optJSONObject(0)
                ?: throw LlmException(ErrType.EMPTY, "Gemini 응답이 비어 있음")
            val outParts = cand.optJSONObject("content")?.optJSONArray("parts") ?: JSONArray()
            val sb = StringBuilder()
            for (i in 0 until outParts.length()) {
                val part = outParts.getJSONObject(i)
                if (part.optBoolean("thought", false)) continue
                sb.append(part.optString("text"))
            }
            val out = cleanModelText(sb.toString())
            if (out.isBlank()) {
                throw LlmException(ErrType.EMPTY, "Gemini 응답이 비어 있음 (finishReason=${cand.optString("finishReason")})")
            }
            return out
        }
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
                // 조각을 이미 보냈으면 다른 형식으로 다시 보내 중복 출력하지 않는다
                if (e.type != ErrType.BAD_REQUEST || emitted) throw e
                last = e
            }
        }
        throw last ?: LlmException(ErrType.BAD_REQUEST, "요청 형식 오류")
    }

    private suspend fun callStream(
        p: Provider, key: String, model: String, req: LlmRequest, v: Variant, onDelta: suspend (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val parts = JSONArray()
        parts.put(JSONObject().put("text", if (v.mergeSystem) req.system + "\n\n" + req.user else req.user))
        if (!v.dropImages) req.imagesJpegB64.forEach {
            parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", it)))
        }
        val gen = JSONObject().put("temperature", req.temperature).put("maxOutputTokens", req.maxTokens)
        if (v.json) gen.put("responseMimeType", "application/json")
        when (v.thinking) {
            "budget0" -> gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            null -> {}
            else -> gen.put("thinkingConfig", JSONObject().put("thinkingLevel", v.thinking))
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", gen)
        if (!v.mergeSystem) body.put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", req.system))))
        val modelPath = if (model.startsWith("models/")) model else "models/$model"
        val request = Request.Builder()
            .url("${p.baseUrl}/$modelPath:streamGenerateContent?alt=sse")
            .header("x-goog-api-key", key)
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(JSON_TYPE))
            .build()
        val call = http.newCall(request)
        currentCoroutineContext().job.invokeOnCompletion { runCatching { call.cancel() } }
        val resp = try {
            call.execute()
        } catch (e: IOException) {
            throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
        }
        resp.use { r ->
            if (!r.isSuccessful) {
                val text = r.body?.string().orEmpty()
                throw classifyError(r.code, text, r.header("Retry-After"))
            }
            val source = r.body?.source() ?: throw LlmException(ErrType.EMPTY, "Gemini 스트림 본문이 비어 있음")
            val sb = StringBuilder()
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = source.readUtf8Line() ?: break
                val data = SseStream.dataOf(line) ?: continue
                if (data == SseStream.DONE) break
                val delta = SseStream.geminiDelta(data)
                if (delta.isNotEmpty()) {
                    sb.append(delta)
                    onDelta(delta)
                }
            }
            val out = cleanModelText(sb.toString())
            if (out.isBlank()) throw LlmException(ErrType.EMPTY, "Gemini 스트림 응답이 비어 있음")
            out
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

class OpenAiClient(private val http: OkHttpClient) : LlmClient {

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
    )

    private val memo = java.util.concurrent.ConcurrentHashMap<String, Variant>()

    /** 생각(추론) 단계를 줄이는 매개변수. 지원하는 모델에만 붙인다. */
    fun reasoningParams(p: Provider, model: String): Map<String, Any>? {
        val lower = model.lowercase()
        return when {
            p.id == "openrouter" -> mapOf("reasoning" to JSONObject().put("effort", "low"))
            lower.contains("gpt-oss") -> mapOf("reasoning_effort" to "low")
            p.id == "groq" && lower.contains("qwen3") -> mapOf("reasoning_effort" to "none")
            else -> null
        }
    }

    fun variantsFor(p: Provider, model: String, req: LlmRequest): List<Variant> {
        val r = req.fast && reasoningParams(p, model) != null
        val img = req.imagesJpegB64.isNotEmpty()
        val out = mutableListOf<Variant>()
        // 1) 기본 (json 모드 + 추론 줄이기)
        out += Variant(req.json, r)
        if (img) {
            // 2) 이미지가 원인이라면 json 모드는 유지한 채 이미지만 빼 본다
            out += Variant(req.json, r, dropImages = true)
        }
        // 3) 추론 줄이기 설정 제거
        if (r) out += Variant(req.json, false, dropImages = img)
        // 4) json(response_format) 모드 끔
        out += Variant(false, false, dropImages = img)
        // 5) system 메시지 거부 대응: user 앞에 합침
        out += Variant(false, false, mergeSystem = true, dropImages = img)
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
        val all = variantsFor(p, modelId, req)
        val memoKey = "${p.id}/$modelId|${req.fast}|${req.json}|img=${req.imagesJpegB64.isNotEmpty()}"
        val start = memo[memoKey]?.let { all.indexOf(it) }?.takeIf { it >= 0 } ?: 0
        var last: LlmException? = null
        for (i in start until all.size) {
            val v = all[i]
            try {
                val out = call(p, key, modelId, req, v)
                memo[memoKey] = v
                return out
            } catch (e: LlmException) {
                val m = e.message.orEmpty().lowercase()
                val paramProblem = e.type == ErrType.BAD_REQUEST ||
                    (e.type == ErrType.NOT_FOUND && (m.contains("response_format") || m.contains("parameter") || m.contains("json") || m.contains("reasoning")))
                if (!paramProblem) throw e
                last = e
            }
        }
        throw last ?: LlmException(ErrType.BAD_REQUEST, "요청 형식 오류")
    }

    private suspend fun call(p: Provider, key: String?, model: String, req: LlmRequest, v: Variant): String {
        val json = v.json
        val sys = req.system.trim()
        val merged = v.mergeSystem || sys.isEmpty()
        val userText = if (merged && sys.isNotEmpty()) sys + "\n\n" + req.user else req.user
        val images = if (v.dropImages) emptyList() else req.imagesJpegB64
        val messages = JSONArray()
        if (!merged) messages.put(JSONObject().put("role", "system").put("content", sys))
        if (images.isEmpty()) {
            messages.put(JSONObject().put("role", "user").put("content", userText))
        } else {
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", userText))
            images.forEach {
                content.put(
                    JSONObject().put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$it"))
                )
            }
            messages.put(JSONObject().put("role", "user").put("content", content))
        }
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            // 1.0.25 — 조사·설명 응답이 잘리지 않게 8192 까지 허용한다. 이 값을 거부하는 모델은 smallTokens 단계(2048)로 내려간다
            // 1.0.49 — 16,384 까지 허용해 긴 답변(글쓰기·학습·코딩)이 중간에 잘리지 않게 한다
            .put("max_tokens", if (v.smallTokens) req.maxTokens.coerceIn(64, 2048) else req.maxTokens.coerceIn(64, 16384))
        if (!v.noTemperature) body.put("temperature", req.temperature.coerceIn(0.0, 1.0))
        if (json) body.put("response_format", JSONObject().put("type", "json_object"))
        if (v.reasoning) reasoningParams(p, model)?.forEach { (k, value) -> body.put(k, value) }

        val rb = Request.Builder()
            .url("${p.baseUrl.trim().trimEnd('/')}/chat/completions")
            .post(body.toString().toRequestBody(JSON_TYPE))
        if (!key.isNullOrBlank()) rb.header("Authorization", "Bearer ${key.trim()}")
        // 빈 이름·빈 값 헤더는 OkHttp 가 예외를 내므로 걸러 낸다
        p.extraHeaders.forEach { (hk, hv) -> if (hk.isNotBlank() && hv.isNotBlank()) rb.header(hk.trim(), hv.trim()) }

        val resp = try {
            http.newCall(rb.build()).await()
        } catch (e: IOException) {
            throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
        }
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw classifyError(it.code, text, it.header("Retry-After"))
            val o = try { JSONObject(text) } catch (e: Exception) {
                throw LlmException(ErrType.EMPTY, "응답을 해석할 수 없음: ${text.take(200)}")
            }
            // OpenRouter 는 200 응답 안에 error 를 넣어 보내기도 한다
            o.optJSONObject("error")?.let { err ->
                throw classifyError(err.optInt("code", 500), o.toString(), null)
            }
            val choice = o.optJSONArray("choices")?.optJSONObject(0)
                ?: throw LlmException(ErrType.EMPTY, "응답에 choices 가 없음")
            val msg = choice.optJSONObject("message") ?: JSONObject()
            val content = when (val c = msg.opt("content")) {
                is String -> c
                is JSONArray -> (0 until c.length()).joinToString("") { i -> c.optJSONObject(i)?.optString("text").orEmpty() }
                else -> ""
            }
            val out = cleanModelText(content)
            if (out.isBlank()) throw LlmException(ErrType.EMPTY, "모델 응답이 비어 있음 (finish_reason=${choice.optString("finish_reason")})")
            return out
        }
    }

    /**
     * 1.0.47 — OpenAI 호환 SSE 스트리밍 (`stream: true`).
     * Groq·Cerebras·OpenAI·OpenRouter·Mistral·Anthropic 호환 주소 모두 이 경로로 1500타 수준 실시간 출력을 한다.
     */
    override suspend fun stream(p: Provider, key: String?, model: String, req: LlmRequest, onDelta: suspend (String) -> Unit): String {
        if (p.needsKey && key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "${p.name} API 키가 없습니다")
        val modelId = model.trim()
        if (modelId.isEmpty()) throw LlmException(ErrType.BAD_REQUEST, "모델 이름이 비어 있음")
        val all = variantsFor(p, modelId, req)
        val memoKey = "${p.id}/$modelId|${req.fast}|${req.json}|img=${req.imagesJpegB64.isNotEmpty()}"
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
                val m = e.message.orEmpty().lowercase()
                val paramProblem = e.type == ErrType.BAD_REQUEST ||
                    (e.type == ErrType.NOT_FOUND && (m.contains("response_format") || m.contains("parameter") || m.contains("json") || m.contains("reasoning") || m.contains("stream")))
                if (!paramProblem || emitted) throw e
                last = e
            }
        }
        throw last ?: LlmException(ErrType.BAD_REQUEST, "요청 형식 오류")
    }

    private suspend fun callStream(
        p: Provider, key: String?, model: String, req: LlmRequest, v: Variant, onDelta: suspend (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val sys = req.system.trim()
        val merged = v.mergeSystem || sys.isEmpty()
        val userText = if (merged && sys.isNotEmpty()) sys + "\n\n" + req.user else req.user
        val images = if (v.dropImages) emptyList() else req.imagesJpegB64
        val messages = JSONArray()
        if (!merged) messages.put(JSONObject().put("role", "system").put("content", sys))
        if (images.isEmpty()) {
            messages.put(JSONObject().put("role", "user").put("content", userText))
        } else {
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", userText))
            images.forEach {
                content.put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$it")))
            }
            messages.put(JSONObject().put("role", "user").put("content", content))
        }
        val body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("stream", true)
            // 1.0.49 — 스트리밍도 16,384 까지 허용해 긴 답변이 토큰 한도로 중간에 끊기지 않게 한다
            .put("max_tokens", if (v.smallTokens) req.maxTokens.coerceIn(64, 2048) else req.maxTokens.coerceIn(64, 16384))
        if (!v.noTemperature) body.put("temperature", req.temperature.coerceIn(0.0, 1.0))
        if (v.json) body.put("response_format", JSONObject().put("type", "json_object"))
        if (v.reasoning) reasoningParams(p, model)?.forEach { (k, value) -> body.put(k, value) }
        val rb = Request.Builder()
            .url("${p.baseUrl.trim().trimEnd('/')}/chat/completions")
            .header("Accept", "text/event-stream")
            .post(body.toString().toRequestBody(JSON_TYPE))
        if (!key.isNullOrBlank()) rb.header("Authorization", "Bearer ${key.trim()}")
        p.extraHeaders.forEach { (hk, hv) -> if (hk.isNotBlank() && hv.isNotBlank()) rb.header(hk.trim(), hv.trim()) }
        val call = http.newCall(rb.build())
        currentCoroutineContext().job.invokeOnCompletion { runCatching { call.cancel() } }
        val resp = try {
            call.execute()
        } catch (e: IOException) {
            throw LlmException(ErrType.NETWORK, "네트워크 오류: ${e.message}")
        }
        resp.use { r ->
            if (!r.isSuccessful) {
                val text = r.body?.string().orEmpty()
                throw classifyError(r.code, text, r.header("Retry-After"))
            }
            val source = r.body?.source() ?: throw LlmException(ErrType.EMPTY, "응답 스트림이 비어 있음")
            val sb = StringBuilder()
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = source.readUtf8Line() ?: break
                val data = SseStream.dataOf(line) ?: continue
                if (data == SseStream.DONE) break
                SseStream.errorOf(data)?.let { throw classifyError(500, data, null) }
                val delta = SseStream.openAiDelta(data)
                if (delta.isNotEmpty()) {
                    sb.append(delta)
                    onDelta(delta)
                }
            }
            val out = cleanModelText(sb.toString())
            if (out.isBlank()) throw LlmException(ErrType.EMPTY, "모델 스트림 응답이 비어 있음")
            out
        }
    }

    override suspend fun listModels(p: Provider, key: String?): List<ModelInfo> {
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
}
