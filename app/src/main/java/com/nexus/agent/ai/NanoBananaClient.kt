package com.nexus.agent.ai

import com.nexus.agent.NexusApp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder

/**
 * 1.0.25 — 이미지 생성은 Agnes 대신 무조건 Google Gemini 나노바나나(Nano Banana) 이미지 모델을 쓴다.
 * 동영상(Agnes agnes-video-2.5-flash)만 Agnes 를 유지한다.
 *
 * - 엔드포인트: POST https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={geminiApiKey}
 * - 요청 본문: contents + generationConfig { responseModalities: ["TEXT","IMAGE"], imageConfig: { aspectRatio } }
 * - 응답 본문: candidates[0].content.parts[] 의 inlineData(mimeType, data=base64) 와 text
 * 이 파일의 [NanoBananaApi] 는 Android 의존성이 없는 순수 요청/응답 해석 로직이라 단위 테스트로 그대로 검증한다.
 */
/** 1.0.26 — HTTP 코드·본문을 함께 담는 나노바나나 오류. 무료 엔진 자동 폴백 판단(429·키 없음 등)에 쓴다. */
class NanoBananaException(val code: Int?, message: String, val body: String = "") : IOException(message)

data class NanoModel(val id: String, val label: String, val hint: String)

data class NanoBananaResult(
    val imageB64: String = "",
    val mime: String = "image/png",
    val text: String = "",
    val modelUsed: String = "",
)

object NanoBananaApi {
    /** Google(Gemini) API 키는 SecureStore 의 key_gemini 를 그대로 쓴다 (AI 엔진의 Google Gemini 키와 같은 칸) */
    const val KEY_NAME = "key_gemini"
    const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    const val DEFAULT_MODEL = "gemini-2.5-flash-image"
    const val KEY_URL = "https://aistudio.google.com/apikey"
    const val MISSING_KEY_MESSAGE = "Gemini API 키가 필요해요"

    /** 사용자가 고를 수 있는 나노바나나 모델 옵션 */
    val MODELS: List<NanoModel> = listOf(
        NanoModel("gemini-2.5-flash-image", "나노바나나 (기본)", "가장 안정적인 기본 이미지 모델"),
        NanoModel("gemini-3.1-flash-image", "나노바나나 3.1 Flash", "빠른 최신 이미지 모델"),
        NanoModel("gemini-3-pro-image", "나노바나나 3 Pro", "고품질 이미지 생성"),
        NanoModel("gemini-3.1-flash-lite-image", "나노바나나 3.1 Lite", "가벼운 저지연 이미지 모델"),
    )

    /** Gemini 이미지 API 가 지원하는 비율 */
    val ASPECT_RATIOS: List<String> = listOf("1:1", "3:4", "4:3", "9:16", "16:9")

    fun modelLabel(id: String): String = MODELS.firstOrNull { it.id == id }?.label ?: id

    fun validModel(model: String?): String =
        model?.trim()?.takeIf { m -> MODELS.any { it.id == m } } ?: DEFAULT_MODEL

    fun validRatio(ratio: String?): String =
        ratio?.trim()?.takeIf { it in ASPECT_RATIOS } ?: "1:1"

    /** POST 주소. 키는 쿼리 파라미터 key 로 넘긴다. */
    fun endpoint(model: String, key: String): String {
        val m = validModel(model)
        val k = URLEncoder.encode(key.trim(), "UTF-8")
        return "$BASE/models/$m:generateContent?key=$k"
    }

    /**
     * generateContent 요청 JSON.
     * - contents: 사용자 글 + (선택) 참고 이미지 inlineData
     * - generationConfig.responseModalities = ["TEXT", "IMAGE"]
     * - generationConfig.imageConfig.aspectRatio = 1:1 | 3:4 | 4:3 | 9:16 | 16:9
     */
    fun requestJson(
        prompt: String,
        aspectRatio: String = "1:1",
        refImages: List<String> = emptyList(),
        refMime: String = "image/jpeg",
    ): String {
        val parts = JSONArray()
        parts.put(JSONObject().put("text", prompt.trim()))
        refImages.map { it.trim() }.filter { it.isNotEmpty() }.take(4).forEach { b64 ->
            val data = if (b64.startsWith("data:")) b64.substringAfter(',') else b64
            val mime = if (b64.startsWith("data:")) b64.substringAfter("data:").substringBefore(';').ifBlank { refMime } else refMime
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().put("mimeType", mime).put("data", data),
                )
            )
        }
        val gen = JSONObject()
            .put("responseModalities", JSONArray().put("TEXT").put("IMAGE"))
            .put("imageConfig", JSONObject().put("aspectRatio", validRatio(aspectRatio)))
        return JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", gen)
            .toString()
    }

    /** generateContent 응답에서 첫 이미지(inlineData)와 글(text)을 꺼낸다. */
    fun parseResponse(body: String): NanoBananaResult {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return NanoBananaResult()
        val cand = o.optJSONArray("candidates")?.optJSONObject(0)
        val parts = cand?.optJSONObject("content")?.optJSONArray("parts")
        var b64 = ""
        var mime = "image/png"
        val text = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
                if (inline != null) {
                    val d = inline.optString("data").trim()
                    if (d.isNotEmpty() && b64.isEmpty()) {
                        b64 = d
                        mime = inline.optString("mimeType").ifBlank { inline.optString("mime_type") }.ifBlank { "image/png" }
                    }
                }
                val t = p.optString("text", "")
                if (t.isNotBlank()) text.append(t)
            }
        }
        return NanoBananaResult(imageB64 = b64, mime = mime, text = text.toString().trim())
    }

    /** 선택한 모델이 없거나 구형이라 오류가 났는지 (다른 모델이라면 기본 모델로 폴백) */
    fun isModelUnavailable(code: Int, body: String): Boolean {
        if (code == 404) return true
        if (code != 400 && code != 422) return false
        val lower = body.lowercase()
        val keys = listOf(
            "not found", "is not supported", "not supported", "unsupported", "does not exist", "doesn't exist",
            "unknown model", "invalid model", "not available", "not exist", "supported for generatecontent",
            "model not found", "no such model",
        )
        return keys.any { lower.contains(it) }
    }

    /** 이 오류에서 기본 모델(gemini-2.5-flash-image)로 자동 폴백해야 하는지. 폴백 대상이 없으면 null. */
    fun fallbackModelFor(model: String, code: Int, body: String): String? {
        val m = validModel(model)
        if (m == DEFAULT_MODEL) return null
        return if (isModelUnavailable(code, body)) DEFAULT_MODEL else null
    }

    /** HTTP 오류를 사람이 읽을 수 있는 안내 문장으로 바꾼다. */
    fun errorMessage(code: Int, body: String): String {
        val parsed = runCatching { JSONObject(body.trim()) }.getOrNull()
        val detail = parsed?.let { o ->
            val e = o.opt("error")
            when (e) {
                is JSONObject -> e.optString("message")
                is String -> e
                else -> o.optString("detail").ifBlank { o.optString("message") }
            }
        }.orEmpty().trim()
        val tail = detail.ifBlank { body.trim().take(160) }
        return when (code) {
            400 -> "요청 형식 오류: $tail"
            401, 403 -> "Gemini API 키 인증 실패 — 설정 → Google Gemini API 키를 확인해 주세요. ($tail)"
            404 -> "모델 또는 주소를 찾을 수 없음: $tail"
            429 -> "요청 한도에 걸렸어요. 잠시 뒤 다시 시도해 주세요. ($tail)"
            in 500..599 -> "Gemini 서버 오류($code): $tail"
            else -> "오류($code): $tail"
        }
    }
}

/**
 * 1.0.25 — 나노바나나 실제 HTTP 호출.
 * 키는 [NanoBananaApi.KEY_NAME](key_gemini) 에 저장된 Google Gemini 키를 그대로 쓴다.
 * 선택한 모델이 구형/미지원(404·400)이면 gemini-2.5-flash-image 로 자동 폴백한다.
 */
class NanoBananaClient(private val app: NexusApp) {
    private val http: OkHttpClient get() = app.http
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun hasKey(): Boolean = app.secure.has(NanoBananaApi.KEY_NAME)

    fun key(): String = app.secure.get(NanoBananaApi.KEY_NAME).orEmpty().trim()

    /** 지금 설정에서 고른 이미지 모델 (없거나 모르는 값이면 기본 모델) */
    fun selectedModel(): String = NanoBananaApi.validModel(runCatching { app.settings.imageModel }.getOrDefault(NanoBananaApi.DEFAULT_MODEL))

    suspend fun generateImage(
        prompt: String,
        aspectRatio: String = "1:1",
        model: String = selectedModel(),
        refImages: List<String> = emptyList(),
    ): NanoBananaResult {
        val k = key()
        if (k.isEmpty()) throw NanoBananaException(null, "${NanoBananaApi.MISSING_KEY_MESSAGE}. 설정의 Google Gemini API 키 칸에서 연결해 주세요.")
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        var m = NanoBananaApi.validModel(model)
        val body = NanoBananaApi.requestJson(prompt, aspectRatio, refImages)
        while (true) {
            val request = Request.Builder()
                .url(NanoBananaApi.endpoint(m, k))
                .header("Content-Type", "application/json")
                .post(body.toRequestBody(jsonType))
                .build()
            val resp = try {
                http.newCall(request).await()
            } catch (e: IOException) {
                throw NanoBananaException(null, "나노바나나 연결 실패: ${e.message}")
            }
            val text = resp.use { r ->
                val t = r.body?.string().orEmpty()
                if (!r.isSuccessful) {
                    val fb = NanoBananaApi.fallbackModelFor(m, r.code, t)
                    if (fb != null) {
                        m = fb
                        return@use null
                    }
                    throw NanoBananaException(r.code, NanoBananaApi.errorMessage(r.code, t), t)
                }
                t
            }
            if (text == null) continue // 기본 모델로 폴백 재시도
            val result = NanoBananaApi.parseResponse(text)
            val blocked = runCatching { JSONObject(text).optJSONObject("promptFeedback")?.optString("blockReason") }.getOrNull()
            if (result.imageB64.isBlank()) {
                val why = result.text.ifBlank { blocked?.let { "요청이 차단됨: $it" } ?: "이미지가 응답에 없어요" }
                throw NanoBananaException(200, "이미지를 받지 못했어요: ${why.take(200)}", text)
            }
            return result.copy(modelUsed = m)
        }
    }
}
