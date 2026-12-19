package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.23 — Agnes AI 단일 미디어 엔진 (동영상 agnes-video-2.5-flash · 이미지 agnes-image-2.5-flash).
 * 다른 동영상 AI(Zhipu·Kling 등)는 넣지 않고 Agnes AI 하나로 통일한다.
 *
 * - 동영상 생성: POST https://apihub.agnes-ai.com/v1/videos
 * - 동영상 조회: GET  https://apihub.agnes-ai.com/agnesapi?video_id=<VIDEO_ID>&model_name=agnes-video-2.5-flash
 * - 이미지 생성: POST https://apihub.agnes-ai.com/v1/images/generations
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

data class AgnesImageResult(
    val url: String = "",
    val b64: String = "",
    val revisedPrompt: String = "",
)

object AgnesApi {
    const val KEY_NAME = "key_agnes"
    const val BASE = "https://apihub.agnes-ai.com"
    const val VIDEOS_URL = "$BASE/v1/videos"
    const val IMAGES_URL = "$BASE/v1/images/generations"
    const val VIDEO_MODEL = "agnes-video-2.5-flash"
    const val IMAGE_MODEL = "agnes-image-2.5-flash"
    const val VIDEO_SIZE = "720P"
    const val KEY_URL = "https://platform.agnes-ai.com/"

    val ASPECTS = listOf("16:9", "9:16", "1:1", "4:3", "3:4", "21:9")
    val IMAGE_RATIOS = listOf("1:1", "16:9", "9:16", "4:3", "3:4", "3:2", "2:3", "21:9")
    val IMAGE_SIZES = listOf("1K", "2K")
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

    /** POST /v1/images/generations 요청 본문. size 는 1K/2K 티어 + ratio 조합, response_format 은 extra_body 안에 넣는다. */
    fun imageRequestJson(
        prompt: String,
        ratio: String = "1:1",
        size: String = "1K",
        refImages: List<String> = emptyList(),
        b64: Boolean = false,
    ): String {
        val o = JSONObject()
            .put("model", IMAGE_MODEL)
            .put("prompt", prompt.trim())
            .put("n", 1)
            .put("size", if (size in IMAGE_SIZES) size else "1K")
            .put("ratio", if (ratio in IMAGE_RATIOS) ratio else "1:1")
        val refs = refImages.map { it.trim() }.filter { it.isNotEmpty() }.take(4)
        val extra = JSONObject()
        if (refs.isNotEmpty()) {
            extra.put("image", JSONArray(refs))
            extra.put("response_format", if (b64) "b64_json" else "url")
        } else {
            o.put("return_base64", b64)
        }
        if (extra.length() > 0) o.put("extra_body", extra)
        return o.toString()
    }

    /** 이미지 생성 응답 해석: data[0].url 또는 data[0].b64_json */
    fun parseImageResponse(body: String): AgnesImageResult {
        val o = runCatching { JSONObject(body.trim()) }.getOrNull() ?: return AgnesImageResult()
        val d = o.optJSONArray("data")?.optJSONObject(0)
        val url = d?.optString("url")?.trim()?.takeIf { it.startsWith("http") && it != "null" }
            ?: o.optString("url").trim().takeIf { it.startsWith("http") }.orEmpty()
        val b64 = d?.optString("b64_json")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
            ?: o.optString("b64_json").trim().takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
        val revised = d?.optString("revised_prompt")?.trim()?.takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
        return AgnesImageResult(url, b64, revised)
    }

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

    /** 사용자에게 보여 줄 무료 한도 안내 (2026-12 기준 문서) */
    const val FREE_NOTE =
        "agnes-video-2.5-flash · agnes-image-2.5-flash — 무료 체험 기간에는 \$0 로 쓸 수 있어요. " +
            "동영상은 4~12초 · 720P, 하루 한도는 24시간 기준으로 초기화돼요. 같은 키로 이미지도 만들 수 있어요."
}
