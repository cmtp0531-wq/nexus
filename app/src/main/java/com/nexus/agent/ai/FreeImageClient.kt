package com.nexus.agent.ai

import android.util.Base64
import com.nexus.agent.NexusApp
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.random.Random

/**
 * 1.0.26 — 무료 이미지 생성 엔진 2종 + 통합 라우팅.
 *
 * 1) Cloudflare Workers AI (`@cf/black-forest-labs/flux-1-schnell`)
 *    - 키 2개(SecureStore): key_cf_account_id (Account ID), key_cf_api_token (Workers AI API Token)
 *    - POST https://api.cloudflare.com/client/v4/accounts/{accountId}/ai/run/@cf/black-forest-labs/flux-1-schnell
 *    - 헤더 Authorization: Bearer {apiToken}, Content-Type: application/json
 *    - 본문 {"prompt":"...", "num_steps":4, "width":.., "height":..} (512~1024, 비율별)
 *    - 응답 {"result":{"image":"<base64>"}, "success":true}
 *
 * 2) Pollinations Classic (키·가입 불필요)
 *    - GET https://image.pollinations.ai/prompt/{URLEncodedPrompt}?width={w}&height={h}&seed={randomSeed}
 *    - 비율: 1:1→768x768, 3:4→576x768, 4:3→768x576, 9:16→432x768, 16:9→768x432
 *    - 응답: 이미지 바이너리(Content-Type 이 image/… ) → Base64. 402(FREE_LIMIT) 면 Retry-After 로 안내 문구.
 *
 * 이 파일의 [CloudflareImageApi] · [PollinationsApi] · [ImageRouting] 은 Android 의존성이 없는 순수 로직이라
 * 단위 테스트로 그대로 검증한다.
 */

// ─────────────────────────── Cloudflare Workers AI (FLUX.1 schnell) ───────────────────────────

data class ImageEngineOption(val id: String, val label: String, val hint: String)

object CloudflareImageApi {
    const val KEY_ACCOUNT = "key_cf_account_id"
    const val KEY_TOKEN = "key_cf_api_token"
    const val MODEL = "@cf/black-forest-labs/flux-1-schnell"
    const val BASE = "https://api.cloudflare.com/client/v4/accounts"
    const val KEY_URL = "https://dash.cloudflare.com/"
    const val LABEL = "Cloudflare FLUX"
    const val MISSING_KEY_MESSAGE = "Cloudflare Workers AI(Account ID · API Token)가 필요해요"

    /** FLUX.1 schnell 권장 스텝 수 */
    const val NUM_STEPS = 4
    const val DEFAULT_SIZE = 1024
    const val MIN_DIM = 512
    const val MAX_DIM = 1024

    val ASPECT_RATIOS: List<String> = listOf("1:1", "3:4", "4:3", "9:16", "16:9")

    fun validRatio(ratio: String?): String =
        ratio?.trim()?.takeIf { it in ASPECT_RATIOS } ?: "1:1"

    /**
     * aspectRatio 에 맞춘 width×height. 512~1024 범위, 8의 배수(FLUX 요구).
     * 1:1 → 1024x1024, 3:4 → 768x1024, 4:3 → 1024x768, 9:16 → 576x1024, 16:9 → 1024x576
     */
    fun size(ratio: String?): Pair<Int, Int> = when (validRatio(ratio)) {
        "3:4" -> 768 to 1024
        "4:3" -> 1024 to 768
        "9:16" -> 576 to 1024
        "16:9" -> 1024 to 576
        else -> 1024 to 1024
    }

    /** POST 주소. 계정 ID 는 경로에 들어간다. */
    fun endpoint(accountId: String): String =
        "$BASE/${accountId.trim()}/ai/run/$MODEL"

    /** {"prompt":"...", "num_steps":4, "width":.., "height":..} */
    fun requestJson(prompt: String, aspectRatio: String = "1:1"): String {
        val (w, h) = size(aspectRatio)
        return JSONObject()
            .put("prompt", prompt.trim())
            .put("num_steps", NUM_STEPS)
            .put("width", w.coerceIn(MIN_DIM, MAX_DIM))
            .put("height", h.coerceIn(MIN_DIM, MAX_DIM))
            .toString()
    }

    /** Base64 머리글(매직 바이트)로 이미지 MIME 판별 — PNG("iVBOR"), JPEG("/9j/"), WebP("UklGR") */
    fun mimeFromBase64(b64: String): String {
        val s = b64.trim().removePrefix("data:image/png;base64,").removePrefix("data:image/jpeg;base64,")
        return when {
            s.startsWith("/9j/") -> "image/jpeg"
            s.startsWith("iVBOR") -> "image/png"
            s.startsWith("UklGR") -> "image/webp"
            else -> "image/png"
        }
    }

    /** errors[0].message 등 Cloudflare 오류 본문에서 사람이 읽을 메시지를 꺼낸다. */
    fun errorDetail(body: String): String {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return body.trim().take(160)
        val arr = o.optJSONArray("errors")
        val msgs = mutableListOf<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i)?.optString("message").orEmpty().trim()
                if (m.isNotEmpty()) msgs += m
            }
        }
        if (msgs.isEmpty()) {
            val m = o.optString("message").trim().ifBlank { o.optString("detail").trim() }
            if (m.isNotEmpty()) msgs += m
        }
        return msgs.joinToString(" · ").ifBlank { body.trim().take(160) }
    }

    /**
     * 응답 파서: {"result":{"image":"<base64>"}, "success":true}
     * success=false 거나 이미지가 없으면 text 에 오류 사유를 담아 돌려준다.
     */
    fun parseResponse(body: String): NanoBananaResult {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull()
            ?: return NanoBananaResult(text = body.trim().take(160))
        val success = o.optBoolean("success", true)
        val raw = o.optJSONObject("result")?.optString("image").orEmpty().trim()
        val b64 = if (raw.startsWith("data:")) raw.substringAfter(',') else raw
        if (b64.isEmpty() || !success) {
            return NanoBananaResult(text = errorDetail(body))
        }
        return NanoBananaResult(imageB64 = b64, mime = mimeFromBase64(b64), modelUsed = MODEL)
    }

    /** HTTP 오류를 사람이 읽을 수 있는 안내 문장으로 바꾼다. */
    fun errorMessage(code: Int, body: String): String {
        val detail = errorDetail(body)
        return when (code) {
            400 -> "요청 오류: $detail"
            401, 403 -> "Cloudflare 인증 실패 — Account ID 와 Workers AI API Token 을 확인해 주세요. ($detail)"
            402, 429 -> "Cloudflare 무료 한도에 걸렸어요. 잠시 뒤 다시 시도해 주세요. ($detail)"
            404 -> "Cloudflare 모델 또는 계정 주소를 찾을 수 없음: $detail"
            in 500..599 -> "Cloudflare 서버 오류($code): $detail"
            else -> "Cloudflare 오류($code): $detail"
        }
    }
}

// ─────────────────────────── Pollinations Classic (키·가입 불필요) ───────────────────────────

object PollinationsApi {
    const val BASE = "https://image.pollinations.ai/prompt"
    const val LABEL = "Pollinations"
    const val FREE_LIMIT = "FREE_LIMIT"

    val ASPECT_RATIOS: List<String> = listOf("1:1", "3:4", "4:3", "9:16", "16:9")

    fun validRatio(ratio: String?): String =
        ratio?.trim()?.takeIf { it in ASPECT_RATIOS } ?: "1:1"

    /** Pollinations 비율별 크기: 1:1→768x768, 3:4→576x768, 4:3→768x576, 9:16→432x768, 16:9→768x432 */
    fun size(ratio: String?): Pair<Int, Int> = when (validRatio(ratio)) {
        "3:4" -> 576 to 768
        "4:3" -> 768 to 576
        "9:16" -> 432 to 768
        "16:9" -> 768 to 432
        else -> 768 to 768
    }

    /** 프롬프트를 경로용 URL 인코딩(공백은 %20) */
    fun encodePrompt(prompt: String): String =
        URLEncoder.encode(prompt.trim(), "UTF-8").replace("+", "%20")

    /** GET https://image.pollinations.ai/prompt/{URLEncodedPrompt}?width={w}&height={h}&seed={randomSeed} */
    fun endpoint(prompt: String, aspectRatio: String = "1:1", seed: Long = 1L): String {
        val (w, h) = size(aspectRatio)
        return "$BASE/${encodePrompt(prompt)}?width=$w&height=$h&seed=$seed"
    }

    /** 402 FREE_LIMIT 응답의 Retry-After(초 또는 HTTP-date)를 초 단위로 해석한다. */
    fun retryAfterSeconds(header: String?): Long? {
        val raw = header?.trim().orEmpty()
        if (raw.isEmpty()) return null
        raw.toLongOrNull()?.let { return it.coerceAtLeast(0) }
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
        val t = runCatching { fmt.parse(raw)?.time }.getOrNull() ?: return null
        return ((t - System.currentTimeMillis()) / 1000).coerceAtLeast(0)
    }

    /** Retry-After 값을 "N초 뒤 / N분 뒤 / N시간 뒤 / 곧" 으로 바꾼다. */
    fun retryText(retryAfter: String?): String {
        val sec = retryAfterSeconds(retryAfter) ?: return "잠시 뒤"
        return when {
            sec <= 0 -> "곧"
            sec >= 3600 -> "${(sec + 3599) / 3600}시간 뒤"
            sec >= 60 -> "${(sec + 59) / 60}분 뒤"
            else -> "${sec}초 뒤"
        }
    }

    /** 402 이거나 본문에 FREE_LIMIT 이 있으면 무료 한도 초과 */
    fun isFreeLimit(code: Int, body: String): Boolean =
        code == 402 || body.contains(FREE_LIMIT, ignoreCase = true)

    /** 402 FREE_LIMIT 안내 문구 (Retry-After 값을 읽어 언제 다시 시도할지 알려 준다) */
    fun limitMessage(retryAfter: String? = null): String =
        "Pollinations 무료 한도(FREE_LIMIT)에 걸렸어요. ${retryText(retryAfter)} 다시 시도해 주세요."

    fun errorMessage(code: Int, body: String, retryAfter: String? = null): String = when {
        isFreeLimit(code, body) -> limitMessage(retryAfter)
        code == 429 -> "Pollinations 요청이 몰렸어요. ${retryText(retryAfter)} 다시 시도해 주세요."
        code == 400 -> "요청 오류: ${body.trim().take(160)}"
        code in 500..599 -> "Pollinations 서버 오류($code): ${body.trim().take(160)}"
        else -> "Pollinations 오류($code): ${body.trim().take(160)}"
    }

    /** Content-Type 헤더(우선) 또는 매직 바이트로 이미지 MIME 판별 */
    fun mimeOf(contentType: String?, bytes: ByteArray): String {
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (ct.startsWith("image/")) return ct
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return "image/jpeg"
        if (bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()) return "image/png"
        if (bytes.size >= 4 && String(bytes, 0, 4, Charsets.ISO_8859_1) == "RIFF") return "image/webp"
        return "image/jpeg"
    }
}

// ─────────────────────────── 통합 이미지 라우팅 (자동 폴백) ───────────────────────────

object ImageRouting {
    const val AUTO = "auto"
    const val NANO = "nano"
    const val CLOUDFLARE = "cloudflare"
    const val POLLINATIONS = "pollinations"

    const val NANO_LABEL = "나노바나나"

    /** 이미지 엔진 선택 옵션 (Settings · ImageScreen 공용) */
    val OPTIONS: List<ImageEngineOption> = listOf(
        ImageEngineOption(AUTO, "자동 (나노바나나 → Cloudflare → Pollinations)", "Gemini 키가 없거나 한도(429)면 무료 엔진으로 자동 폴백"),
        ImageEngineOption(NANO, "나노바나나 (Gemini)", "Google Gemini 이미지 모델 — 실패 시 무료 엔진으로 자동 폴백"),
        ImageEngineOption(CLOUDFLARE, "Cloudflare FLUX (무료 ~170장/일)", "Workers AI flux-1-schnell · 하루 무료 뉴런 한도"),
        ImageEngineOption(POLLINATIONS, "Pollinations (키 없이 무료)", "가입·키 없이 바로 생성"),
    )

    fun validEngine(id: String?): String =
        id?.trim()?.takeIf { v -> OPTIONS.any { it.id == v } } ?: AUTO

    /** 화면에 보여 줄 짧은 엔진 이름 (자동 | 나노바나나 | Cloudflare FLUX | Pollinations) */
    fun engineLabel(id: String?): String = when (validEngine(id)) {
        NANO -> NANO_LABEL
        CLOUDFLARE -> CloudflareImageApi.LABEL
        POLLINATIONS -> PollinationsApi.LABEL
        else -> "자동"
    }

    /** 옵션 전체 라벨 (예: "Cloudflare FLUX (무료 ~170장/일)") */
    fun optionLabel(id: String?): String =
        OPTIONS.firstOrNull { it.id == validEngine(id) }?.label ?: OPTIONS.first().label

    /** 저장 파일 이름 접두사 */
    fun filePrefix(engine: String?): String = when (validEngine(engine)) {
        NANO -> NANO_LABEL
        CLOUDFLARE -> "Cloudflare"
        POLLINATIONS -> "Pollinations"
        else -> NANO_LABEL
    }

    /**
     * 실행 순서.
     * - 자동 · 나노바나나: (Gemini 키 있으면) 나노바나나 → (Cloudflare 키 있으면) Cloudflare FLUX → Pollinations(키 없이 무료)
     * - Cloudflare: (Cloudflare 키 있으면) Cloudflare FLUX → Pollinations
     * - Pollinations: Pollinations
     */
    fun plan(engine: String?, hasGemini: Boolean, hasCloudflare: Boolean): List<String> {
        val steps = mutableListOf<String>()
        when (validEngine(engine)) {
            CLOUDFLARE -> {
                if (hasCloudflare) steps += CLOUDFLARE
                steps += POLLINATIONS
            }
            POLLINATIONS -> steps += POLLINATIONS
            else -> { // AUTO · NANO
                if (hasGemini) steps += NANO
                if (hasCloudflare) steps += CLOUDFLARE
                steps += POLLINATIONS
            }
        }
        return steps
    }

    /**
     * 나노바나나 실패를 무료 엔진 폴백으로 넘길지.
     * 키 없음·네트워크 오류(code null), 429(무료 티어 limit:0 포함), 인증/한도/쿼터/서버 오류면 true.
     */
    fun shouldFallbackFromNano(code: Int?, body: String = ""): Boolean {
        if (code == null) return true
        if (code == 429 || code == 401 || code == 403 || code == 404 || code == 408 || code in 500..599) return true
        val l = body.lowercase(Locale.US)
        return l.contains("resource_exhausted") || l.contains("quota") ||
            l.contains("limit\": 0") || l.contains("limit: 0") || l.contains("limit\":0") ||
            l.contains("api_key_invalid") || l.contains("api key not valid") || l.contains("invalid api key") ||
            l.contains("rate limit") || l.contains("exceeded")
    }

    /** Gemini 429 본문이 "무료 티어 한도 0" 인지 (limit: 0 · RESOURCE_EXHAUSTED) */
    fun isFreeTierLimitZero(code: Int, body: String): Boolean {
        if (code != 429) return false
        val l = body.lowercase(Locale.US)
        return (l.contains("limit\": 0") || l.contains("limit: 0") || l.contains("limit\":0") || l.contains("limit:0")) &&
            (l.contains("resource_exhausted") || l.contains("quota") || l.contains("exceeded"))
    }

    /** Cloudflare 실패 시 Pollinations 로 넘어갈지 — 키 없음·한도·인증·서버·네트워크·기타 모두 폴백 */
    fun shouldFallbackFromCloudflare(code: Int?): Boolean = true
}

/** 통합 라우팅 결과 (어느 엔진으로 만들었는지 포함) */
data class ImageGenResult(
    val imageB64: String,
    val mime: String = "image/png",
    val engine: String = ImageRouting.NANO,
    val engineLabel: String = ImageRouting.NANO_LABEL,
    val modelUsed: String = "",
    val text: String = "",
    val note: String = "",
)

// ─────────────────────────── 실제 HTTP 호출 ───────────────────────────

/** Cloudflare Workers AI(FLUX.1 schnell) · Pollinations Classic 실제 HTTP 호출 */
class FreeImageClient(private val app: NexusApp) {
    private val http: OkHttpClient get() = app.http
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun accountId(): String = app.secure.get(CloudflareImageApi.KEY_ACCOUNT).orEmpty().trim()
    fun apiToken(): String = app.secure.get(CloudflareImageApi.KEY_TOKEN).orEmpty().trim()
    fun hasCloudflareAccount(): Boolean = accountId().isNotEmpty()
    fun hasCloudflareToken(): Boolean = apiToken().isNotEmpty()
    fun hasCloudflare(): Boolean = hasCloudflareAccount() && hasCloudflareToken()

    /** Cloudflare Workers AI FLUX.1 schnell 로 이미지 생성 */
    suspend fun generateCloudflare(prompt: String, aspectRatio: String = "1:1"): ImageGenResult {
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        val acc = accountId()
        val tok = apiToken()
        if (acc.isEmpty() || tok.isEmpty()) {
            throw IOException("${CloudflareImageApi.MISSING_KEY_MESSAGE}. 설정의 Cloudflare Workers AI 칸에서 연결해 주세요.")
        }
        val request = Request.Builder()
            .url(CloudflareImageApi.endpoint(acc))
            .header("Authorization", "Bearer $tok")
            .header("Content-Type", "application/json")
            .post(CloudflareImageApi.requestJson(prompt, aspectRatio).toRequestBody(jsonType))
            .build()
        val resp = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw IOException("Cloudflare 연결 실패: ${e.message}")
        }
        val text = resp.use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException(CloudflareImageApi.errorMessage(r.code, t))
            t
        }
        val parsed = CloudflareImageApi.parseResponse(text)
        if (parsed.imageB64.isBlank()) {
            throw IOException("Cloudflare 이미지를 받지 못했어요: ${parsed.text.ifBlank { "이미지가 응답에 없어요" }.take(200)}")
        }
        return ImageGenResult(
            imageB64 = parsed.imageB64,
            mime = parsed.mime,
            engine = ImageRouting.CLOUDFLARE,
            engineLabel = CloudflareImageApi.LABEL,
            modelUsed = CloudflareImageApi.MODEL,
            text = parsed.text,
        )
    }

    /** Pollinations Classic (키·가입 불필요) 으로 이미지 생성 */
    suspend fun generatePollinations(
        prompt: String,
        aspectRatio: String = "1:1",
        seed: Long = Random.nextLong(1L, 1_000_000_000L),
    ): ImageGenResult {
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        val request = Request.Builder()
            .url(PollinationsApi.endpoint(prompt, aspectRatio, seed))
            .header("Accept", "image/*")
            .get()
            .build()
        val resp = try {
            http.newCall(request).await()
        } catch (e: IOException) {
            throw IOException("Pollinations 연결 실패: ${e.message}")
        }
        val (bytes, contentType) = resp.use { r ->
            if (!r.isSuccessful) {
                val t = r.body?.string().orEmpty()
                throw IOException(PollinationsApi.errorMessage(r.code, t, r.header("Retry-After")))
            }
            val b = r.body?.bytes() ?: ByteArray(0)
            b to r.header("Content-Type")
        }
        if (bytes.isEmpty()) throw IOException("Pollinations 이미지를 받지 못했어요: 빈 응답")
        val mime = PollinationsApi.mimeOf(contentType, bytes)
        return ImageGenResult(
            imageB64 = Base64.encodeToString(bytes, Base64.NO_WRAP),
            mime = mime,
            engine = ImageRouting.POLLINATIONS,
            engineLabel = PollinationsApi.LABEL,
            modelUsed = "pollinations-classic",
        )
    }
}

// ─────────────────────────── 통합 라우터: 자동 (나노바나나 → Cloudflare → Pollinations) ───────────────────────────

/**
 * 이미지 생성 통합 진입점. ImageScreen · 채팅 generate_image 모두 이걸 쓴다.
 * 자동/나노바나나 선택 시 Gemini 키가 없거나 429(무료 티어 limit:0) 등으로 실패하면
 * Cloudflare 키가 있으면 Cloudflare FLUX → 없거나 실패하면 Pollinations Classic 으로 자동 폴백해
 * 이미지가 반드시 나오게 한다.
 */
class ImageRouter(
    private val app: NexusApp,
    private val nano: NanoBananaClient = NanoBananaClient(app),
) {
    private val free = FreeImageClient(app)

    fun hasGemini(): Boolean = nano.hasKey()
    fun hasCloudflare(): Boolean = free.hasCloudflare()

    /** 어떤 키도 없이도 Pollinations 로 만들 수 있으니 항상 사용 가능 */
    fun available(): Boolean = true

    suspend fun generate(
        prompt: String,
        aspectRatio: String = "1:1",
        model: String = nano.selectedModel(),
        refImages: List<String> = emptyList(),
        engine: String = runCatching { app.settings.imageEngine }.getOrDefault(ImageRouting.AUTO),
    ): ImageGenResult {
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        val chosen = ImageRouting.validEngine(engine)
        val plan = ImageRouting.plan(chosen, hasGemini(), hasCloudflare())
        val notes = mutableListOf<String>()

        if ((chosen == ImageRouting.AUTO || chosen == ImageRouting.NANO) && ImageRouting.NANO !in plan) {
            notes += "Gemini 키가 없어 무료 엔진으로 넘어갔어요."
        }
        if (chosen == ImageRouting.CLOUDFLARE && ImageRouting.CLOUDFLARE !in plan) {
            notes += "Cloudflare 키가 없어 Pollinations로 만들었어요."
        }

        var lastError = "이미지를 만들지 못했어요"
        for ((idx, step) in plan.withIndex()) {
            val hasNext = idx < plan.lastIndex
            try {
                val res: ImageGenResult = when (step) {
                    ImageRouting.NANO -> {
                        val r = nano.generateImage(prompt, aspectRatio, model, refImages)
                        ImageGenResult(
                            imageB64 = r.imageB64,
                            mime = r.mime,
                            engine = ImageRouting.NANO,
                            engineLabel = ImageRouting.NANO_LABEL,
                            modelUsed = r.modelUsed.ifBlank { model },
                            text = r.text,
                        )
                    }
                    ImageRouting.CLOUDFLARE -> free.generateCloudflare(prompt, aspectRatio)
                    else -> free.generatePollinations(prompt, aspectRatio)
                }
                var note = notes.joinToString(" ")
                if (refImages.isNotEmpty() && step != ImageRouting.NANO) {
                    note = (note + " 참고 이미지 편집은 나노바나나에서만 돼서 글로 새로 만들었어요.").trim()
                }
                return res.copy(note = note.trim())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                val canFallback = when (step) {
                    ImageRouting.NANO -> e is NanoBananaException &&
                        (e.code == null || e.code == 200 || ImageRouting.shouldFallbackFromNano(e.code, e.body))
                    else -> hasNext
                }
                if (!canFallback || !hasNext) {
                    throw IOException(if (plan.size > 1) "이미지를 만들지 못했어요: $lastError" else lastError)
                }
                notes += when (step) {
                    ImageRouting.NANO -> "나노바나나가 실패해서(${shortReason(e)}) ${ImageRouting.engineLabel(plan[idx + 1])}로 대신 만들었어요."
                    ImageRouting.CLOUDFLARE -> "Cloudflare FLUX가 실패해서 Pollinations로 대신 만들었어요."
                    else -> ""
                }
            }
        }
        throw IOException("이미지를 만들지 못했어요: $lastError")
    }

    private fun shortReason(e: Exception): String {
        val m = e.message.orEmpty().trim()
        return when {
            m.contains("429") || m.contains("한도") -> "한도 초과"
            m.contains("키") -> "키 없음/인증 실패"
            m.isBlank() -> e.javaClass.simpleName
            else -> m.replace("\n", " ").take(42)
        }
    }
}
