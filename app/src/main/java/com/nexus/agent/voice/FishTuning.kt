package com.nexus.agent.voice

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URLEncoder

/** 1.0.32 — Fish Audio 목소리 한 건 (GET /model 응답 items[]) */
data class FishVoice(
    val id: String,
    val title: String,
    val description: String = "",
    val languages: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
) {
    val displayName: String get() = title.ifBlank { id }

    fun metaLine(): String = listOf(
        title.takeIf { it.isNotBlank() && it != id }.orEmpty(),
        languages.take(3).joinToString("/"),
        tags.take(4).joinToString(", "),
    ).filter { it.isNotBlank() }.joinToString(" · ")
}

/**
 * 1.0.32 — Fish Audio TTS 순수 로직 (단위 테스트 대상).
 *
 * 공식 REST API 규격:
 *  - TTS 생성: POST https://api.fish.audio/v1/tts
 *      헤더  Authorization: Bearer {apiKey} · Content-Type: application/json · model: {fishModel}
 *      본문  {"text": "…(최대 2500자)", "format": "mp3", "reference_id": "…"}  (reference_id 는 Voice ID 가 있을 때만)
 *      응답  MP3 바이너리
 *  - 목소리 목록: GET https://api.fish.audio/model?language=ko&sort_by=score&page_size=30&page_number=1
 *      헤더  Authorization: Bearer {apiKey} (비로그인 공개 조회도 가능)
 *      응답  items[]._id · title
 *
 * 오디오 태그([laughs]·[sighs]·[whispers] …)는 s3-pro-free · s3-pro · s2.1-pro · drama-3 모델이 지원한다.
 */
object FishTuning {
    /** SecureStore 에 저장하는 Fish Audio API 키 이름 */
    const val KEY_NAME = "key_fish_audio"
    const val BASE = "https://api.fish.audio"
    const val TTS_URL = "$BASE/v1/tts"
    const val MODEL_URL = "$BASE/model"
    const val KEY_URL = "https://fish.audio/app/api-keys/"
    const val DEFAULT_MODEL = "s3-pro-free"
    const val MAX_TEXT = 2500
    /** 1.0.36 — s3-pro-free 는 생성이 느려 1500자씩 묶으면 타임아웃이 났다. 2~3문장(약 280자)씩 묶어 첫 소리를 빠르게 받는다 */
    const val MAX_CHUNK_CHARS = 280
    /** 1.0.44 — Fish 전용 HTTP 타임아웃(초): 연결 5초 · 읽기 35초 · 전체 50초. 타임아웃 시 즉시 기기 TTS 로 폴백한다 */
    const val CONNECT_TIMEOUT_SEC = 5L
    const val READ_TIMEOUT_SEC = 35L
    const val CALL_TIMEOUT_SEC = 50L
    const val DEFAULT_LANGUAGE = "ko"
    const val DEFAULT_SORT = "score"
    const val DEFAULT_PAGE_SIZE = 30

    /** 선택 가능한 모델 — 기본값 s3-pro-free 는 $0 무료 티어 */
    val MODELS: List<Pair<String, String>> = listOf(
        "s3-pro-free" to "S3 Pro Free (무료 · 오디오 태그)",
        "s3-pro" to "S3 Pro (오디오 태그)",
        "s2.1-pro-free" to "S2.1 Pro Free (무료)",
        "s2.1-pro" to "S2.1 Pro (오디오 태그)",
    )

    /** ElevenLabs v3 처럼 [laughs]·[sighs]·[whispers] 인라인 오디오 태그를 지원하는 Fish 모델 */
    private val AUDIO_TAG_MODELS = setOf("s3-pro-free", "s3-pro", "s2.1-pro", "drama-3")

    fun effectiveModel(configured: String?): String {
        val m = configured?.trim().orEmpty()
        return if (MODELS.any { it.first == m }) m else DEFAULT_MODEL
    }

    fun modelLabel(model: String): String = MODELS.firstOrNull { it.first == model }?.second ?: model

    /** 오디오 태그 지원 여부 — s3-pro-free · s3-pro · s2.1-pro · drama-3 이면 true */
    fun supportsAudioTags(model: String?): Boolean = model?.trim()?.lowercase() in AUDIO_TAG_MODELS

    fun bearer(apiKey: String): String = "Bearer ${apiKey.trim()}"

    /** POST /v1/tts 요청 헤더 (Authorization · Content-Type · model) */
    fun ttsHeaders(apiKey: String, model: String = DEFAULT_MODEL): List<Pair<String, String>> = listOf(
        "Authorization" to bearer(apiKey),
        "Content-Type" to "application/json",
        "model" to effectiveModel(model),
    )

    /**
     * POST /v1/tts 요청 본문 JSON.
     *  - text: 최대 2500자
     *  - format: "mp3"
     *  - reference_id: 사용자가 입력한 Voice ID (비어 있지 않을 때만 포함 — 비면 Fish Audio 기본 목소리)
     */
    fun requestBody(text: String, voiceId: String = ""): JSONObject {
        val o = JSONObject()
            .put("text", text.trim().take(MAX_TEXT))
            .put("format", "mp3")
        val ref = voiceId.trim()
        if (ref.isNotEmpty()) o.put("reference_id", ref)
        return o
    }

    /** GET /model 목소리 목록 주소 — 기본은 한국어 인기순(language=ko&sort_by=score&page_size=30&page_number=1) */
    fun voicesUrl(
        language: String = DEFAULT_LANGUAGE,
        sortBy: String = DEFAULT_SORT,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        pageNumber: Int = 1,
        selfOnly: Boolean = false,
    ): String {
        val lang = URLEncoder.encode(language.trim().ifEmpty { DEFAULT_LANGUAGE }, "UTF-8")
        val sort = URLEncoder.encode(sortBy.trim().ifEmpty { DEFAULT_SORT }, "UTF-8")
        val base = "$MODEL_URL?language=$lang&sort_by=$sort&page_size=${pageSize.coerceIn(1, 100)}&page_number=${pageNumber.coerceAtLeast(1)}"
        return if (selfOnly) "$base&self=true" else base
    }

    /** GET /model 응답(JSON 문자열)에서 목소리 목록을 꺼낸다. `items[]._id` · `title`. */
    fun parseVoices(json: String): List<FishVoice> {
        val root = runCatching { JSONTokener(json.trim()).nextValue() }.getOrNull() ?: return emptyList()
        val arr: JSONArray = when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("items")
                ?: root.optJSONArray("data")
                ?: root.optJSONArray("models")
                ?: JSONArray()
            else -> JSONArray()
        }
        val out = mutableListOf<FishVoice>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("_id").ifBlank { o.optString("id") }.trim()
            if (id.isBlank()) continue
            val title = o.optString("title").ifBlank { o.optString("name") }.trim().ifBlank { id }
            out += FishVoice(
                id = id,
                title = title,
                description = o.optString("description").trim(),
                languages = stringList(o.optJSONArray("languages")),
                tags = stringList(o.optJSONArray("tags")),
            )
        }
        return out.distinctBy { it.id }
    }

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) out += s
        }
        return out
    }

    /** 설정 화면·목록에 보여 줄 한 줄 요약 */
    fun voiceLine(v: FishVoice): String = listOf(v.displayName, v.id, v.metaLine())
        .filter { it.isNotBlank() }.joinToString(" · ")
}
