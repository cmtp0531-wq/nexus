package com.nexus.agent.agent

import com.nexus.agent.NexusApp
import com.nexus.agent.ai.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

/**
 * 1.0.23 — Agnes AI 실제 HTTP 호출 (Bearer key_agnes).
 * 요청/응답 해석은 [AgnesApi] 에 두고, 이 클래스는 네트워크·다운로드만 담당한다.
 */
class AgnesClient(private val app: NexusApp) {
    private val http: OkHttpClient get() = app.http
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun hasKey(): Boolean = app.secure.has(AgnesApi.KEY_NAME)

    fun key(): String = app.secure.get(AgnesApi.KEY_NAME).orEmpty().trim()

    private fun requireKey(): String {
        val k = key()
        if (k.isEmpty()) throw IOException("Agnes API 키가 연결되지 않았어요. 설정 → API 키에서 연결해 주세요.")
        return k
    }

    /** POST /v1/videos → 비동기 작업 생성 */
    suspend fun createVideo(req: AgnesVideoRequest): AgnesTask {
        val k = requireKey()
        if (req.prompt.trim().isEmpty()) throw IOException("영상 프롬프트를 입력해 주세요.")
        if (req.mode == VideoMode.KEYFRAME && req.firstFrame.isNullOrBlank() && req.lastFrame.isNullOrBlank()) {
            throw IOException("키프레임 모드는 첫 프레임 이미지가 최소 한 장 필요해요.")
        }
        if (req.mode == VideoMode.REFERENCE && req.images.none { it.isNotBlank() }) {
            throw IOException("참고 이미지 모드는 참고 이미지가 최소 한 장 필요해요.")
        }
        val body = AgnesApi.videoRequestJson(req)
        val request = Request.Builder()
            .url(AgnesApi.VIDEOS_URL)
            .header("Authorization", "Bearer $k")
            .post(body.toRequestBody(jsonType))
            .build()
        val text = try {
            http.newCall(request).await().use { r ->
                val t = r.body?.string().orEmpty()
                if (!r.isSuccessful) throw IOException(AgnesApi.errorMessage(r.code, t))
                t
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Agnes 연결 실패: ${e.message}")
        }
        val task = AgnesApi.parseTask(text)
        if (task.videoId.isBlank() && task.id.isBlank()) throw IOException("영상 작업 ID를 받지 못했어요: ${text.take(160)}")
        return task
    }

    /** GET /agnesapi?video_id=…&model_name=agnes-video-2.5-flash */
    suspend fun retrieveVideo(videoId: String): AgnesTask {
        val k = requireKey()
        val request = Request.Builder()
            .url(AgnesApi.videoRetrieveUrl(videoId))
            .header("Authorization", "Bearer $k")
            .get().build()
        val text = http.newCall(request).await().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException(AgnesApi.errorMessage(r.code, t))
            t
        }
        return AgnesApi.parseTask(text)
    }

    /** 완료/실패가 될 때까지 2초 간격으로 조회한다 (최대 [timeoutMs]). */
    suspend fun waitForVideo(videoId: String, timeoutMs: Long = 6 * 60_000L, onProgress: (AgnesTask) -> Unit = {}): AgnesTask {
        val started = System.currentTimeMillis()
        var last = AgnesTask("", videoId, "pending")
        var failures = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                last = retrieveVideo(videoId)
                failures = 0
                onProgress(last)
                if (AgnesApi.isDone(last.status) || AgnesApi.isFailed(last.status)) return last
            } catch (e: IOException) {
                failures++
                if (failures >= 4) throw e
            }
            if (System.currentTimeMillis() - started > timeoutMs) {
                throw IOException("영상 생성이 시간 안에 끝나지 않았어요 (${timeoutMs / 1000}초 초과).")
            }
            delay(2000L)
        }
    }

    /** POST /v1/images/generations */
    suspend fun generateImage(
        prompt: String,
        ratio: String = "1:1",
        size: String = "1K",
        refImages: List<String> = emptyList(),
        b64: Boolean = refImages.isEmpty() && false,
    ): AgnesImageResult {
        val k = requireKey()
        if (prompt.trim().isEmpty()) throw IOException("이미지 프롬프트를 입력해 주세요.")
        val body = AgnesApi.imageRequestJson(prompt, ratio, size, refImages, b64)
        val request = Request.Builder()
            .url(AgnesApi.IMAGES_URL)
            .header("Authorization", "Bearer $k")
            .post(body.toRequestBody(jsonType))
            .build()
        val text = http.newCall(request).await().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IOException(AgnesApi.errorMessage(r.code, t))
            t
        }
        val result = AgnesApi.parseImageResponse(text)
        if (result.url.isBlank() && result.b64.isBlank()) throw IOException("이미지 결과를 받지 못했어요: ${text.take(160)}")
        return result
    }

    /** 생성된 미디어를 기기로 내려받는다 (agnes 호스트면 인증 헤더 첨부). */
    suspend fun download(url: String, dest: File) {
        val rb = Request.Builder().url(url).get()
        if (url.contains("agnes-ai.com")) {
            val k = key()
            if (k.isNotEmpty()) rb.header("Authorization", "Bearer $k")
        }
        val bytes = http.newCall(rb.build()).await().use { r ->
            if (!r.isSuccessful) throw IOException("다운로드 실패 (HTTP ${r.code})")
            r.body?.bytes() ?: throw IOException("다운로드 내용이 비어 있어요")
        }
        withContext(Dispatchers.IO) {
            dest.parentFile?.mkdirs()
            dest.writeBytes(bytes)
        }
    }
}
