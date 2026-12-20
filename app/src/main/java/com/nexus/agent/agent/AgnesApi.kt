package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * 1.0.25 — Agnes AI 는 동영상(agnes-video-2.5-flash)만 담당한다.
 * 이미지 생성은 Agnes 를 쓰지 않고 무조건 나노바나나(Google Gemini, [com.nexus.agent.ai.NanoBananaClient])로 만든다.
 *
 * - 동영상 생성: POST https://apihub.agnes-ai.com/v1/videos
 * - 동영상 조회: GET  https://apihub.agnes-ai.com/agnesapi?video_id=<VIDEO_ID>&model_name=agnes-video-2.5-flash
 * 이 파일은 Android 의존성이 없는 순수 요청/응답 해석 로직이라 단위 테스트로 그대로 검증한다.
 */
enum class VideoMode(val api: String, val label: String, val hint: String) {
    TEXT("text", "텍스트", "글로 장면을 설명해요"),
    KEYFRAME("keyframe", "키프레임", "첫 프레임(과 마지막 프레임) 이미지로 시작과 끝을 잡아요"),
    REFERENCE("reference", "참고 이미지", "참고 이미지의 캐릭터·화풍을 유지하며 만들어요"),
}

data class AgnesVideoRequest(
    val prompt: String,
    val seconds: Int = 5,
    val aspectRatio: String = "16:9",
    val mode: VideoMode = VideoMode.TEXT,
    /** keyframe 모드 첫 프레임 (공개 URL 또는 data:image/...;base64,…) */
    val firstFrame: String? = null,
    /** keyframe 모드 마지막 프레임 */
    val lastFrame: String? = null,
    /** reference 모드 참고 이미지 (최대 5장) */
    val images: List<String> = emptyList(),
)

/**
 * 1.0.33 — Agnes HTTP 오류. 상태 코드와 본문을 함께 들고 있어 503(video_queue_full)·429
 * 대기열 혼잡 응답을 자동 재시도 대상으로 판단한다.
 */
class AgnesHttpException(val code: Int, val body: String, message: String) : IOException(message)

/** 생성 작업 응답/조회 응답을 통일한 형태 */
data class AgnesTask(
    val id: String,
    /** 조회(GET /agnesapi)에 쓰는 video_id */
    val videoId: String,
    val status: String,
    val progress: Int = 0,
    val url: String = "",
    val error: String = "",
    val seconds: String = "",
)

object AgnesApi {
    const val KEY_NAME = "key_agnes"
    const val BASE = "https://apihub.agnes-ai.com"
    const val VIDEOS_URL = "$BASE/v1/videos"
    const val VIDEO_MODEL = "agnes-video-2.5-flash"
    const val VIDEO_SIZE = "720P"
    const val KEY_URL = "https://platform.agnes-ai.com/"

    val ASPECTS = listOf("16:9", "9:16", "1:1", "4:3", "3:4", "21:9")
    const val SECONDS_MIN = 4
    const val SECONDS_MAX = 12

    fun clampSeconds(seconds: Int): Int = seconds.coerceIn(SECONDS_MIN, SECONDS_MAX)

    /** POST /v1/videos 요청 본문 (문자열). Flash 는 720P 고정·seconds 는 "4"~"12" 문자열·n=1 */
    fun videoRequestJson(req: AgnesVideoRequest): String {
        val mode = req.mode
        val o = JSONObject()
            .put("model", VIDEO_MODEL)
            .put("prompt", req.prompt.trim())
            .put("seconds", clampSeconds(req.seconds).toString())
            .put("mode", mode.api)
            .put("size", VIDEO_SIZE)
            .put("n", 1)
        if (mode != VideoMode.KEYFRAME) o.put("aspect_ratio", req.aspectRatio.takeIf { it in ASPECTS } ?: "16:9")
        when (mode) {
            VideoMode.TEXT -> {}
            VideoMode.KEYFRAME -> {
                req.firstFrame?.trim()?.takeIf { it.isNotEmpty() }?.let { o.put("first_frame", it) }
                req.lastFrame?.trim()?.takeIf { it.isNotEmpty() }?.let { o.put("last_frame", it) }
                // keyframe 에서도 비율을 지정할 수 있게 함께 보낸다 (기본 16:9)
                o.put("aspect_ratio", req.aspectRatio.takeIf { it in ASPECTS } ?: "16:9")
            }
            VideoMode.REFERENCE -> {
                val imgs = req.images.map { it.trim() }.filter { it.isNotEmpty() }.take(5)
                if (imgs.isNotEmpty()) o.put("images", JSONArray(imgs))
            }
        }
        return o.toString()
    }

    /** GET 조회 주소. 모든 모드에서 video_id + model_name=agnes-video-2.5-flash 로 조회한다. */
    fun videoRetrieveUrl(videoId: String): String {
        val enc = java.net.URLEncoder.encode(videoId.trim(), "UTF-8")
        return "$BASE/agnesapi?video_id=$enc&model_name=$VIDEO_MODEL"
    }

    private fun optNonBlank(o: JSONObject, vararg keys: String): String =
        keys.firstNotNullOfOrNull { k ->
            val v = o.optString(k, "").trim()
            if (v.isNotEmpty() && v != "null") v else null
        }.orEmpty()

    /** 생성 응답·조회 응답을 [AgnesTask] 로 해석한다 (필드 위치가 조금 달라도 읽는다). */
    fun parseTask(body: String): AgnesTask {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull()
            ?: return AgnesTask("", "", "failed", error = "응답을 해석할 수 없음: ${body.take(160)}")
        val root = o.optJSONObject("data") ?: o.optJSONObject("video") ?: o
        val videoId = optNonBlank(root, "video_id").ifBlank { optNonBlank(o, "video_id") }
            .ifBlank { optNonBlank(root, "id") }.ifBlank { optNonBlank(o, "id") }
            .ifBlank { optNonBlank(root, "task_id") }.ifBlank { optNonBlank(o, "task_id") }
        val taskId = optNonBlank(root, "id").ifBlank { optNonBlank(o, "id") }.ifBlank { optNonBlank(root, "task_id") }
        val status = (optNonBlank(root, "status").ifBlank { optNonBlank(o, "status") }.ifBlank { "pending" }).lowercase()
        val progress = listOf(root.optInt("progress", -1), o.optInt("progress", -1)).firstOrNull { it >= 0 } ?: 0
        val url = listOf(
            optNonBlank(root, "url"), optNonBlank(o, "url"),
            optNonBlank(root, "video_url"), optNonBlank(o, "video_url"),
            optNonBlank(root, "output_url"),
        ).firstOrNull { it.startsWith("http") }.orEmpty()
        val errRaw: Any? = if (root.has("error")) root.opt("error") else o.opt("error")
        val error = when (errRaw) {
            is JSONObject -> errRaw.optString("message", errRaw.toString())
            is String -> errRaw
            else -> optNonBlank(o, "detail").ifBlank { optNonBlank(root, "detail") }
        }.let { if (it == "null") "" else it }
        val seconds = optNonBlank(root, "seconds").ifBlank { optNonBlank(o, "seconds") }
        return AgnesTask(id = taskId, videoId = videoId, status = status, progress = progress.coerceIn(0, 100), url = url, error = error, seconds = seconds)
    }

    fun isDone(status: String): Boolean = status.lowercase() in setOf("completed", "succeeded", "success", "done", "finished")
    fun isFailed(status: String): Boolean = status.lowercase() in setOf("failed", "error", "cancelled", "canceled", "expired")

    /** HTTP 오류 본문을 사람이 읽을 수 있는 안내 문장으로 바꾼다. */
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
            401, 403 -> "API 키 인증 실패 — 설정에서 Agnes API 키를 확인해 주세요. ($tail)"
            402 -> "크레딧 부족: $tail"
            404 -> "모델 또는 주소를 찾을 수 없음: $tail"
            429 -> "요청 한도에 걸렸어요. 잠시 뒤 다시 시도해 주세요. ($tail)"
            in 500..599 -> "Agnes 서버 오류($code): $tail"
            else -> "오류($code): $tail"
        }
    }

    // ───────── 1.0.33 — 503(video_queue_full)·429 대기열 혼잡 자동 재시도 ─────────

    /** 최대 재시도 횟수 (실패 후 3초 → 6초 → 12초 지수 백오프) */
    const val RETRY_MAX_ATTEMPTS = 3
    val RETRY_DELAYS_MS: List<Long> = listOf(3_000L, 6_000L, 12_000L)

    /** HTTP 503 · 429 이거나 본문에 video_queue_full 이 있으면 재시도 대상 */
    fun isRetryable(code: Int, body: String): Boolean =
        code == 503 || code == 429 || body.contains("video_queue_full", ignoreCase = true)

    /** attempt(1부터) 번째 재시도 대기 시간(ms): 3초 → 6초 → 12초 */
    fun retryDelayMs(attempt: Int): Long = RETRY_DELAYS_MS.getOrElse(attempt - 1) { RETRY_DELAYS_MS.last() }

    /** 재시도 대기 중 UI 에 표시할 상태 문구 */
    fun retryProgressMessage(seconds: Long, attempt: Int, maxAttempts: Int = RETRY_MAX_ATTEMPTS): String =
        "Agnes 대기열 혼잡 · ${seconds}초 후 재시도 (${attempt}/${maxAttempts})…"

    /** 이 예외가 Agnes 대기열 혼잡(503/429/video_queue_full) 응답인지 */
    fun isCongestion(e: Throwable): Boolean = e is AgnesHttpException && isRetryable(e.code, e.body)

    /** 사용자에게 보여 줄 무료 한도 안내 (2026-12 기준 문서) — Agnes 는 이제 동영상 전용 */
    const val FREE_NOTE =
        "agnes-video-2.5-flash — 무료 체험 기간에는 \$0 로 쓸 수 있어요. " +
            "동영상은 4~12초 · 720P, 하루 한도는 24시간 기준으로 초기화돼요. 이미지 생성은 나노바나나(Google Gemini)가 맡아요."
}

/**
 * 1.0.33 — Agnes 대기열 혼잡 재시도 실행기 (Android 의존성 없는 순수 로직).
 * HTTP 503(video_queue_full)·429 이면 [AgnesApi.RETRY_DELAYS_MS] 만큼 기다렸다가 다시 시도하고
 * 매 대기 전에 [onProgress] 로 "Agnes 대기열 혼잡 · N초 후 재시도 (i/3)…" 를 알린다.
 */
object AgnesRetry {
    suspend fun <T> run(
        maxRetries: Int = AgnesApi.RETRY_MAX_ATTEMPTS,
        delayMs: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
        onProgress: (String) -> Unit = {},
        block: suspend () -> T,
    ): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (e: AgnesHttpException) {
                if (attempt >= maxRetries || !AgnesApi.isRetryable(e.code, e.body)) throw e
                attempt++
                val waitMs = AgnesApi.retryDelayMs(attempt)
                onProgress(AgnesApi.retryProgressMessage(waitMs / 1000, attempt, maxRetries))
                delayMs(waitMs)
            }
        }
    }
}
