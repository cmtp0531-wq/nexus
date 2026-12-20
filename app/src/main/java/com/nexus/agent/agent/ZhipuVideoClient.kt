package com.nexus.agent.agent

import com.nexus.agent.NexusApp
import com.nexus.agent.ai.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/**
 * 1.0.33 — Zhipu CogVideoX-Flash 무료 동영상 폴백 클라이언트.
 *
 * 공식 REST API (검증된 규격):
 *  - 생성: POST https://open.bigmodel.cn/api/paas/v4/videos/generations
 *    헤더: Authorization: Bearer {key_zhipu} · Content-Type: application/json
 *    본문: {"model":"cogvideox-flash","prompt":"..."} (+ 이미지가 있으면 "image_url")
 *    ※ cogvideox-flash 는 size·fps 파라미터를 보내면 HTTP 400 이 나므로 절대 포함하지 않는다!
 *  - 조회: GET https://open.bigmodel.cn/api/paas/v4/async-result/{id}  (3~4초 간격, 최대 약 180초)
 *  - SUCCESS → video_result[0].url 에서 MP4 다운로드 · FAIL → 오류 메시지
 *
 * [ZhipuVideoApi] · [ZhipuVideoTask] 는 Android 의존성이 없는 순수 로직이라 단위 테스트로 그대로 검증한다.
 */

/** async-result 응답을 통일한 형태 */
data class ZhipuVideoTask(
    val id: String = "",
    val status: String = "",
    val url: String = "",
    val coverUrl: String = "",
    val error: String = "",
    val requestId: String = "",
)

object ZhipuVideoApi {
    const val KEY_NAME = "key_zhipu"
    const val MODEL = "cogvideox-flash"
    const val LABEL = "Zhipu CogVideoX-Flash"
    const val BASE = "https://open.bigmodel.cn/api/paas/v4"
    const val GENERATIONS_URL = "$BASE/videos/generations"
    const val RESULT_BASE = "$BASE/async-result"
    const val KEY_URL = "https://open.bigmodel.cn/usercenter/apikeys"
    const val MISSING_KEY_MESSAGE = "Zhipu API 키가 연결되지 않았어요. 설정 → API 키의 Zhipu CogVideoX-Flash(무료 폴백) 칸에서 연결해 주세요."

    /** async-result 폴링 간격(3.5초) · 최대 대기 시간(180초) */
    const val POLL_INTERVAL_MS = 3_500L
    const val POLL_TIMEOUT_MS = 180_000L

    /** 헤더: Authorization: Bearer {zhipuKey} · Content-Type: application/json */
    fun headers(apiKey: String): Map<String, String> = mapOf(
        "Authorization" to "Bearer ${apiKey.trim()}",
        "Content-Type" to "application/json",
    )

    /**
     * 생성 요청 본문. model · prompt 만 넣고 이미지가 있을 때만 image_url 을 붙인다.
     * size·fps 는 cogvideox-flash 에서 HTTP 400 을 내므로 절대 넣지 않는다.
     */
    fun requestJson(prompt: String, imageUrl: String? = null): String {
        val o = JSONObject()
            .put("model", MODEL)
            .put("prompt", prompt.trim())
        val img = imageUrl?.trim().orEmpty()
        if (img.isNotEmpty()) o.put("image_url", img)
        return o.toString()
    }

    /** GET async-result 주소 */
    fun resultUrl(id: String): String {
        val enc = URLEncoder.encode(id.trim(), "UTF-8")
        return "$RESULT_BASE/$enc"
    }

    /** 생성 응답({"id": "..."})에서 작업 id 추출. 없으면 빈 문자열 */
    fun parseCreateId(body: String): String {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return ""
        return o.optString("id", "").trim().ifBlank { o.optString("task_id", "").trim() }
    }

    /** async-result 응답 파싱: task_status · video_result[0].url · error */
    fun parseResult(body: String): ZhipuVideoTask {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull()
            ?: return ZhipuVideoTask(status = "FAIL", error = "응답을 해석할 수 없음: ${body.take(160)}")
        val id = o.optString("id", "").trim()
        val requestId = o.optString("request_id", "").trim()
        // Zhipu async-result 는 task_status 를 쓰고, 일부 응답은 status 를 쓴다
        val status = o.optString("task_status", "").trim().ifBlank { o.optString("status", "").trim() }
        val firstVideo = o.optJSONArray("video_result")?.optJSONObject(0)
        val url = firstVideo?.optString("url", "").orEmpty().trim()
        val cover = firstVideo?.optString("cover_image_url", "").orEmpty().trim()
        val errRaw = o.opt("error")
        val err = when (errRaw) {
            is JSONObject -> errRaw.optString("message", "").trim().ifBlank { errRaw.toString() }
            is String -> errRaw.trim()
            else -> o.optString("message", "").trim().ifBlank { o.optString("msg", "").trim() }
        }
        return ZhipuVideoTask(id = id, status = status, url = url, coverUrl = cover, error = err, requestId = requestId)
    }

    fun isDone(status: String): Boolean = status.trim().uppercase() in setOf("SUCCESS", "SUCCEEDED", "SUCCESSFUL")

    fun isFailed(status: String): Boolean = status.trim().uppercase() in setOf("FAIL", "FAILED", "CANCELED", "CANCELLED", "ERROR")

    /** HTTP 오류 본문을 사람이 읽을 수 있는 안내 문장으로 바꾼다. */
    fun errorMessage(code: Int, body: String): String {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull()
        val detail = o?.let { j ->
            val e = j.opt("error")
            when (e) {
                is JSONObject -> e.optString("message", "").trim()
                is String -> e.trim()
                else -> ""
            }.ifBlank { j.optString("message", "").trim().ifBlank { j.optString("msg", "").trim() } }
        }.orEmpty().trim()
        val tail = detail.ifBlank { body.trim().take(160) }
        return when (code) {
            400 -> "요청 형식 오류: $tail"
            401, 403 -> "Zhipu API 키 인증 실패 — 설정에서 Zhipu 키를 확인해 주세요. ($tail)"
            404 -> "Zhipu 모델 또는 주소를 찾을 수 없음: $tail"
            429 -> "Zhipu 요청 한도에 걸렸어요. 잠시 뒤 다시 시도해 주세요. ($tail)"
            in 500..599 -> "Zhipu 서버 오류($code): $tail"
            else -> "Zhipu 오류($code): $tail"
        }
    }

    const val FREE_NOTE =
        "cogvideox-flash — Zhipu 무료 동영상 모델이에요. Agnes 무료 대기열이 꽉 찼을 때(HTTP 503) 자동으로 대신 만들어요. " +
            "size·fps 파라미터는 지원하지 않아 보내지 않습니다."
}

class ZhipuVideoClient(private val app: NexusApp) {
    private val http: OkHttpClient get() = app.http
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun hasKey(): Boolean = app.secure.has(ZhipuVideoApi.KEY_NAME)

    fun key(): String = app.secure.get(ZhipuVideoApi.KEY_NAME).orEmpty().trim()

    private fun requireKey(): String {
        val k = key()
        if (k.isEmpty()) throw IOException(ZhipuVideoApi.MISSING_KEY_MESSAGE)
        return k
    }

    /** POST /api/paas/v4/videos/generations → 비동기 작업 id 반환 */
    suspend fun createVideo(prompt: String, imageUrl: String? = null): String {
        val k = requireKey()
        if (prompt.trim().isEmpty()) throw IOException("영상 프롬프트를 입력해 주세요.")
        val headers = ZhipuVideoApi.headers(k)
        val request = Request.Builder()
            .url(ZhipuVideoApi.GENERATIONS_URL)
            .header("Authorization", headers.getValue("Authorization"))
            .header("Content-Type", headers.getValue("Content-Type"))
            .post(ZhipuVideoApi.requestJson(prompt, imageUrl).toRequestBody(jsonType))
            .build()
        val text = try {
            http.newCall(request).await().use { r ->
                val t = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IOException(ZhipuVideoApi.errorMessage(r.code, t))
                t
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Zhipu 연결 실패: ${e.message}")
        }
        val id = ZhipuVideoApi.parseCreateId(text)
        if (id.isBlank()) throw IOException("Zhipu 영상 작업 ID를 받지 못했어요: ${text.take(160)}")
        return id
    }

    /** GET /api/paas/v4/async-result/{id} */
    suspend fun retrieveVideo(id: String): ZhipuVideoTask {
        val k = requireKey()
        val request = Request.Builder()
            .url(ZhipuVideoApi.resultUrl(id))
            .header("Authorization", ZhipuVideoApi.headers(k).getValue("Authorization"))
            .get()
            .build()
        val text = http.newCall(request).await().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException(ZhipuVideoApi.errorMessage(r.code, t))
            t
        }
        return ZhipuVideoApi.parseResult(text)
    }

    /** SUCCESS·FAIL 이 될 때까지 3~4초 간격으로 조회한다 (최대 [timeoutMs] = 180초). */
    suspend fun waitForVideo(
        id: String,
        timeoutMs: Long = ZhipuVideoApi.POLL_TIMEOUT_MS,
        pollIntervalMs: Long = ZhipuVideoApi.POLL_INTERVAL_MS,
        onProgress: (ZhipuVideoTask) -> Unit = {},
    ): ZhipuVideoTask {
        val started = System.currentTimeMillis()
        var last = ZhipuVideoTask(id = id, status = "PROCESSING")
        var failures = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                last = retrieveVideo(id).let { if (it.id.isBlank()) it.copy(id = id) else it }
                failures = 0
                onProgress(last)
                if (ZhipuVideoApi.isDone(last.status) || ZhipuVideoApi.isFailed(last.status)) return last
            } catch (e: IOException) {
                failures++
                if (failures >= 4) throw e
            }
            if (System.currentTimeMillis() - started > timeoutMs) {
                throw IOException("Zhipu CogVideoX-Flash 영상 생성이 시간 안에 끝나지 않았어요 (${timeoutMs / 1000}초 초과).")
            }
            delay(pollIntervalMs)
        }
    }

    /** 완성된 MP4 를 기기 파일로 내려받는다. */
    suspend fun download(url: String, dest: File) {
        val request = Request.Builder().url(url).get().build()
        val bytes = http.newCall(request).await().use { r ->
            if (!r.isSuccessful) throw IOException("다운로드 실패 (HTTP ${r.code})")
            r.body?.bytes() ?: throw IOException("다운로드 내용이 비어 있어요")
        }
        withContext(Dispatchers.IO) {
            dest.parentFile?.mkdirs()
            dest.writeBytes(bytes)
        }
    }
}
