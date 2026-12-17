package com.nexus.agent.ai

import kotlinx.coroutines.suspendCancellableCoroutine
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
    val maxTokens: Int = 4096,
    val json: Boolean = true,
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

/** 제공업체별 호출 구현 */
interface LlmClient {
    suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String
    suspend fun listModels(p: Provider, key: String?): List<ModelInfo>
}

// ─────────────────────────── Google Gemini (네이티브 API) ───────────────────────────

class GeminiClient(private val http: OkHttpClient) : LlmClient {

    override suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String {
        if (key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "Gemini API 키가 없습니다")
        return try {
            call(p, key, model, req, json = req.json, mergeSystem = false)
        } catch (e: LlmException) {
            // Gemma 등 일부 모델은 JSON 모드나 시스템 지시를 지원하지 않는다 → 한 번만 단순한 형식으로 다시 보낸다.
            if (e.type == ErrType.BAD_REQUEST) call(p, key, model, req, json = false, mergeSystem = true) else throw e
        }
    }

    private suspend fun call(p: Provider, key: String, model: String, req: LlmRequest, json: Boolean, mergeSystem: Boolean): String {
        val parts = JSONArray()
        parts.put(JSONObject().put("text", if (mergeSystem) req.system + "\n\n" + req.user else req.user))
        req.imagesJpegB64.forEach {
            parts.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", it)))
        }
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put(
                "generationConfig", JSONObject()
                    .put("temperature", req.temperature)
                    .put("maxOutputTokens", req.maxTokens)
                    .apply { if (json) put("responseMimeType", "application/json") }
            )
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

    /** JSON 모드를 거부한 모델은 기억해 두고 다음부터 보내지 않는다. */
    private val noJsonModels = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    override suspend fun complete(p: Provider, key: String?, model: String, req: LlmRequest): String {
        if (p.needsKey && key.isNullOrBlank()) throw LlmException(ErrType.NO_KEY, "${p.name} API 키가 없습니다")
        val memoKey = "${p.id}/$model"
        val useJson = req.json && memoKey !in noJsonModels
        return try {
            call(p, key, model, req, useJson)
        } catch (e: LlmException) {
            val m = e.message.orEmpty().lowercase()
            val jsonProblem = useJson && (e.type == ErrType.BAD_REQUEST ||
                (e.type == ErrType.NOT_FOUND && (m.contains("response_format") || m.contains("parameter") || m.contains("json"))))
            if (jsonProblem) {
                noJsonModels += memoKey
                call(p, key, model, req, false)
            } else throw e
        }
    }

    private suspend fun call(p: Provider, key: String?, model: String, req: LlmRequest, json: Boolean): String {
        val messages = JSONArray()
        messages.put(JSONObject().put("role", "system").put("content", req.system))
        if (req.imagesJpegB64.isEmpty()) {
            messages.put(JSONObject().put("role", "user").put("content", req.user))
        } else {
            val content = JSONArray().put(JSONObject().put("type", "text").put("text", req.user))
            req.imagesJpegB64.forEach {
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
            .put("temperature", req.temperature)
            .put("max_tokens", req.maxTokens)
        if (json) body.put("response_format", JSONObject().put("type", "json_object"))

        val rb = Request.Builder()
            .url("${p.baseUrl.trimEnd('/')}/chat/completions")
            .post(body.toString().toRequestBody(JSON_TYPE))
        if (!key.isNullOrBlank()) rb.header("Authorization", "Bearer $key")
        p.extraHeaders.forEach { (k, v) -> rb.header(k, v) }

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

    override suspend fun listModels(p: Provider, key: String?): List<ModelInfo> {
        val rb = Request.Builder().url("${p.baseUrl.trimEnd('/')}/models").get()
        if (!key.isNullOrBlank()) rb.header("Authorization", "Bearer $key")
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
                    label = m.optString("name").ifBlank { id },
                    vision = vision,
                    free = free,
                    context = m.optInt("context_length", m.optInt("context_window", 0)),
                )
            }
            return out.sortedWith(compareByDescending<ModelInfo> { it.free == true }.thenBy { it.id })
        }
    }
}
