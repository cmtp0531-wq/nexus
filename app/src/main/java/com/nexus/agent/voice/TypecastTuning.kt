package com.nexus.agent.voice

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** 1.0.25 — Typecast 음성 목록 한 건 (GET /v3/voices) */
data class TypecastVoice(
    val id: String,
    val korName: String = "",
    val engName: String = "",
    val gender: String = "",
    val age: String = "",
    val previewUrl: String = "",
    /** 이 목소리가 지원하는 감정 프리셋들 (models[].emotions 합집합) */
    val emotions: List<String> = emptyList(),
) {
    val displayName: String get() = korName.ifBlank { engName.ifBlank { id } }

    fun metaLine(): String = listOfNotNull(
        listOf(korName, engName).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(" / ").takeIf { it.isNotBlank() },
        TypecastTuning.genderLabel(gender).takeIf { it.isNotBlank() },
        TypecastTuning.ageLabel(age).takeIf { it.isNotBlank() },
    ).joinToString(" · ")
}

data class TypecastModel(val id: String, val label: String)

/**
 * 1.0.25 — Typecast TTS 순수 로직 (단위 테스트 대상).
 * - 목소리 목록: GET https://api.typecast.ai/v3/voices?model=ssfm-v30  (헤더 X-API-KEY)
 * - 음성 합성 : POST https://api.typecast.ai/v1/text-to-speech        (헤더 X-API-KEY, Content-Type: application/json)
 * 요청 본문: {"voice_id","text","model","output":{"audio_format":"mp3","audio_tempo":…},
 *            "prompt":{"emotion_type":"preset","emotion_preset":…}}
 */
object TypecastTuning {
    /** SecureStore 에 저장하는 Typecast API 키 이름 */
    const val KEY_NAME = "typecast_api_key"
    const val BASE = "https://api.typecast.ai"
    const val TTS_URL = "$BASE/v1/text-to-speech"
    const val VOICES_URL = "$BASE/v3/voices"
    const val KEY_URL = "https://developer.typecast.ai/"
    const val DEFAULT_MODEL = "ssfm-v30"
    const val DEFAULT_EMOTION = "normal"
    const val MAX_TEXT = 2000

    val MODELS: List<TypecastModel> = listOf(
        TypecastModel("ssfm-v30", "SSFM v3.0 (기본)"),
        TypecastModel("ssfm-v31", "SSFM v3.1"),
    )

    /** 감정 프리셋 (emotion_preset) */
    val EMOTIONS: List<Pair<String, String>> = listOf(
        "normal" to "기본",
        "happy" to "기쁨",
        "sad" to "슬픔",
        "angry" to "화남",
        "whisper" to "속삭임",
        "toneup" to "톤업",
        "tonedown" to "톤다운",
    )

    fun effectiveModel(configured: String?): String =
        configured?.trim()?.takeIf { m -> MODELS.any { it.id == m } } ?: DEFAULT_MODEL

    fun effectiveEmotion(configured: String?): String =
        configured?.trim()?.takeIf { e -> EMOTIONS.any { it.first == e } } ?: DEFAULT_EMOTION

    fun modelLabel(model: String): String = MODELS.firstOrNull { it.id == model }?.label ?: model

    fun emotionLabel(emotion: String): String = EMOTIONS.firstOrNull { it.first == emotion }?.second ?: emotion

    fun genderLabel(gender: String): String = when (gender.trim().lowercase()) {
        "female" -> "여성"
        "male" -> "남성"
        else -> ""
    }

    fun ageLabel(age: String): String = when (age.trim().lowercase()) {
        "child" -> "아동"
        "teenager" -> "청소년"
        "young_adult" -> "청년"
        "middle_age" -> "중년"
        "elder" -> "노년"
        else -> ""
    }

    /** GET /v3/voices?model=… 주소 */
    fun voicesUrl(model: String = DEFAULT_MODEL): String =
        "$VOICES_URL?model=${URLEncoder.encode(effectiveModel(model), "UTF-8")}"

    /**
     * POST /v1/text-to-speech 요청 본문.
     * output.audio_format = mp3, audio_tempo = 말하기 속도(0.5~2.0), prompt = preset 감정.
     */
    fun requestJson(
        voiceId: String,
        text: String,
        model: String = DEFAULT_MODEL,
        emotion: String = DEFAULT_EMOTION,
        tempo: Double = 1.0,
        language: String? = null,
    ): String {
        val o = JSONObject()
            .put("voice_id", voiceId.trim())
            .put("text", text.trim().take(MAX_TEXT))
            .put("model", effectiveModel(model))
            .put(
                "output",
                JSONObject()
                    .put("audio_format", "mp3")
                    .put("audio_tempo", tempo.coerceIn(0.5, 2.0)),
            )
            .put(
                "prompt",
                JSONObject()
                    .put("emotion_type", "preset")
                    .put("emotion_preset", effectiveEmotion(emotion)),
            )
        if (!language.isNullOrBlank()) o.put("language", language.trim().lowercase())
        return o.toString()
    }

    /** GET /v3/voices 응답(배열 또는 {voices:[...]})에서 목소리 목록을 꺼낸다. */
    fun parseVoices(json: String): List<TypecastVoice> {
        val root = runCatching { org.json.JSONTokener(json.trim()).nextValue() }.getOrNull() ?: return emptyList()
        val arr: JSONArray = when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("voices") ?: root.optJSONArray("data") ?: root.optJSONArray("items") ?: JSONArray()
            else -> JSONArray()
        }
        val out = mutableListOf<TypecastVoice>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("voice_id").ifBlank { o.optString("voiceId") }.trim()
            if (id.isBlank()) continue
            var kor = ""
            var eng = ""
            when (val vn = o.opt("voice_name")) {
                is JSONObject -> {
                    kor = vn.optString("kor").trim()
                    eng = vn.optString("eng").trim()
                }
                is String -> kor = vn.trim()
            }
            if (kor.isBlank()) kor = o.optString("name").trim()
            val emotions = mutableListOf<String>()
            o.optJSONArray("models")?.let { models ->
                for (j in 0 until models.length()) {
                    val m = models.optJSONObject(j) ?: continue
                    // 모델을 지정하지 않았거나, 지정한 모델이 supported 면 포함
                    m.optJSONArray("emotions")?.let { es ->
                        for (k in 0 until es.length()) {
                            val e = es.optString(k).trim()
                            if (e.isNotEmpty() && e !in emotions) emotions += e
                        }
                    }
                }
            }
            out += TypecastVoice(
                id = id,
                korName = kor,
                engName = eng,
                gender = o.optString("gender").trim(),
                age = o.optString("age").trim(),
                previewUrl = o.optString("preview_url").trim(),
                emotions = emotions,
            )
        }
        return out
    }

    /** 사용자에게 보여 줄 한 줄 요약 */
    fun voiceLine(v: TypecastVoice): String = listOf(v.displayName, v.id, v.metaLine().takeIf { it.isNotBlank() }.orEmpty())
        .filter { it.isNotBlank() }.joinToString(" · ")
}
