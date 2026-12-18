package com.nexus.agent.data

import android.content.Context
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.CustomProvider
import com.nexus.agent.ai.Providers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * 일반 설정 (API 키 제외).
 * 값이 바뀔 때마다 [version] 이 1씩 올라가서 Compose 화면이 다시 그려진다.
 */
class Settings(context: Context) {
    private val p = context.getSharedPreferences("nexus_settings", Context.MODE_PRIVATE)

    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version
    private fun bump() { _version.value = _version.value + 1 }

    // ───────── AI 모델 ─────────

    /** "auto" = 체인 순서대로 자동 전환, "single" = 고른 모델 하나만 사용 */
    var routingMode: String
        get() = p.getString("routing_mode", "auto") ?: "auto"
        set(v) { p.edit().putString("routing_mode", v).apply(); bump() }

    /** 단일 모델 모드에서 쓰는 모델 ("providerId/modelId") */
    var singleModelKey: String
        get() = p.getString("single_model", "") ?: ""
        set(v) { p.edit().putString("single_model", v).apply(); bump() }

    var chain: List<ChainItem>
        get() {
            val raw = p.getString("chain", null) ?: return Providers.recommendedChain()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { ChainItem.fromJson(arr.getJSONObject(it)) }
            } catch (e: Exception) {
                Providers.recommendedChain()
            }
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(it.toJson()) }
            p.edit().putString("chain", arr.toString()).apply(); bump()
        }

    var customProviders: List<CustomProvider>
        get() {
            val raw = p.getString("custom_providers", null) ?: return emptyList()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).map { CustomProvider.fromJson(arr.getJSONObject(it)) }
            } catch (e: Exception) {
                emptyList()
            }
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(it.toJson()) }
            p.edit().putString("custom_providers", arr.toString()).apply(); bump()
        }

    // ───────── 에이전트 ─────────

    var maxSteps: Int
        get() = clampMaxSteps(p.getInt("max_steps", MAX_STEPS_DEFAULT))
        set(v) { p.edit().putInt("max_steps", clampMaxSteps(v)).apply(); bump() }

    /** 비전 모델일 때 화면 캡처 이미지를 함께 보낼지 */
    var sendScreenshot: Boolean
        get() = p.getBoolean("send_screenshot", true)
        set(v) { p.edit().putBoolean("send_screenshot", v).apply(); bump() }

    /** 행동 후 화면이 바뀌기를 기다리는 최소 시간 (ms) */
    var settleMs: Int
        get() = clampSettleMs(p.getInt("settle_ms", SETTLE_MS_DEFAULT))
        set(v) { p.edit().putInt("settle_ms", clampSettleMs(v)).apply(); bump() }

    var showOverlay: Boolean
        get() = p.getBoolean("show_overlay", true)
        set(v) { p.edit().putBoolean("show_overlay", v).apply(); bump() }

    var returnToAppWhenDone: Boolean
        get() = p.getBoolean("return_to_app", false)
        set(v) { p.edit().putBoolean("return_to_app", v).apply(); bump() }

    // ───────── 음성 ─────────

    /** "off" | "final" (결과만) | "progress" (진행 상황도) */
    var voiceFeedback: String
        get() = p.getString("voice_feedback", "final") ?: "final"
        set(v) { p.edit().putString("voice_feedback", v).apply(); bump() }

    /** 대화 모드: 답을 읽은 뒤 바로 다시 듣기 */
    var continuousVoice: Boolean
        get() = p.getBoolean("continuous_voice", false)
        set(v) { p.edit().putBoolean("continuous_voice", v).apply(); bump() }

    /** "system" (기기 TTS) | "elevenlabs" */
    var ttsEngine: String
        get() = p.getString("tts_engine", "system") ?: "system"
        set(v) { p.edit().putString("tts_engine", v).apply(); bump() }

    var elevenVoiceId: String
        get() = p.getString("eleven_voice", "") ?: ""
        set(v) { p.edit().putString("eleven_voice", v.trim()).apply(); bump() }

    var elevenModelId: String
        get() = p.getString("eleven_model", "eleven_multilingual_v2") ?: "eleven_multilingual_v2"
        set(v) { p.edit().putString("eleven_model", v.trim()).apply(); bump() }

    var speechRate: Float
        get() = p.getFloat("speech_rate", 1.05f)
        set(v) { p.edit().putFloat("speech_rate", v.coerceIn(0.5f, 2.0f)).apply(); bump() }

    // ───────── 성격·말투 ─────────

    /** "default" | "friendly" | "tsundere" | "concise" | "custom" */
    var personalityPreset: String
        get() = p.getString("personality_preset", PERSONALITY_DEFAULT) ?: PERSONALITY_DEFAULT
        set(v) { p.edit().putString("personality_preset", v).apply(); bump() }

    /** 직접 입력한 성격·말투 (프리셋이 "custom"이면 이것만, 아니면 프리셋에 덧붙는 추가 지침) */
    var personalityCustom: String
        get() = p.getString("personality_custom", "") ?: ""
        set(v) { p.edit().putString("personality_custom", v).apply(); bump() }

    /** 설정 화면에 보여 줄 현재 성격 이름 */
    fun personalityLabel(): String = personalityLabelOf(personalityPreset)

    /**
     * 지금 설정된 성격·말투 지침. 프롬프트의 말투·성격 섹션에 그대로 들어간다.
     * - 프리셋이 "custom"이면 직접 입력한 내용만 쓴다 (비어 있으면 기본).
     * - 다른 프리셋이면 프리셋 지침 뒤에 직접 입력한 내용을 추가 지침으로 붙인다.
     */
    fun personalityInstruction(): String = buildPersonalityInstruction(personalityPreset, personalityCustom)

    // ───────── 모델 목록 캐시 ─────────

    fun cachedCatalog(providerId: String): JSONObject? =
        p.getString("catalog_$providerId", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun saveCatalog(providerId: String, json: JSONObject) {
        p.edit().putString("catalog_$providerId", json.toString()).apply(); bump()
    }

    // ───────── 오늘 사용량 (모델별) ─────────

    fun usageToday(modelKey: String): Int {
        val day = today()
        return if (p.getString("usage_day", "") == day) p.getInt("usage_$modelKey", 0) else 0
    }

    fun addUsage(modelKey: String) {
        val day = today()
        val e = p.edit()
        if (p.getString("usage_day", "") != day) {
            // 날짜가 바뀌면 사용량을 모두 지운다
            p.all.keys.filter { it.startsWith("usage_") && it != "usage_day" }.forEach { e.remove(it) }
            e.putString("usage_day", day)
            e.putInt("usage_$modelKey", 1)
        } else {
            e.putInt("usage_$modelKey", p.getInt("usage_$modelKey", 0) + 1)
        }
        e.apply()
    }

    private fun today(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())

    companion object {
        /** 한 작업의 최대 단계 (기본 60, 5~500) */
        const val MAX_STEPS_DEFAULT = 60
        const val MAX_STEPS_MIN = 5
        const val MAX_STEPS_MAX = 500
        fun clampMaxSteps(v: Int): Int = v.coerceIn(MAX_STEPS_MIN, MAX_STEPS_MAX)

        /** 행동 후 최소 대기 (기본 200ms, 50~5000ms) */
        const val SETTLE_MS_DEFAULT = 200
        const val SETTLE_MS_MIN = 50
        const val SETTLE_MS_MAX = 5000
        fun clampSettleMs(v: Int): Int = v.coerceIn(SETTLE_MS_MIN, SETTLE_MS_MAX)

        const val PERSONALITY_DEFAULT = "default"
        const val PERSONALITY_FRIENDLY = "friendly"
        const val PERSONALITY_TSUNDERE = "tsundere"
        const val PERSONALITY_CONCISE = "concise"
        const val PERSONALITY_CUSTOM = "custom"

        /** 프리셋별 기본 말투·성격 지침 (화면 표시와 프롬프트에 함께 쓴다) */
        const val PERSONALITY_DEFAULT_INSTRUCTION =
            "기본 말투: 자연스럽고 간결한 비서. 친근하되 과하게 들뜨지 않고, 필요하지 않은 수식어 없이 또박또박 한국어로 말한다."
        const val PERSONALITY_FRIENDLY_INSTRUCTION =
            "밝고 다정한 친구 같은 말투. 따뜻하게 공감하고 편하게 반말로 말하며, 가벼운 농담과 다정한 표현을 곁들인다(다만 과한 이모지·애교는 쓰지 않는다)."
        const val PERSONALITY_TSUNDERE_INSTRUCTION =
            "말수 적고 시크한 츤데레 말투. 짧게 툭툭 던지듯 퉁명스럽게 말하고 다정한 말은 잘 하지 않지만, 일은 확실히 챙기고 결과는 빠짐없이 알려 준다."
        const val PERSONALITY_CONCISE_INSTRUCTION =
            "군더더기 없이 핵심만 짧게 말한다. 인사말·수식어·반복을 빼고 결론과 필요한 정보만 한두 문장으로 전달한다."

        fun personalityLabelOf(preset: String): String = when (preset) {
            PERSONALITY_FRIENDLY -> "다정함"
            PERSONALITY_TSUNDERE -> "츤데레"
            PERSONALITY_CONCISE -> "초간결"
            PERSONALITY_CUSTOM -> "직접 설정"
            else -> "기본"
        }

        /** [personalityPreset] 과 [personalityCustom] 을 하나의 지침 문자열로 조합한다. */
        fun buildPersonalityInstruction(preset: String, custom: String): String {
            val extra = custom.trim()
            if (preset == PERSONALITY_CUSTOM) {
                return if (extra.isNotEmpty()) "사용자가 직접 지정한 성격·말투: $extra" else PERSONALITY_DEFAULT_INSTRUCTION
            }
            val base = when (preset) {
                PERSONALITY_FRIENDLY -> PERSONALITY_FRIENDLY_INSTRUCTION
                PERSONALITY_TSUNDERE -> PERSONALITY_TSUNDERE_INSTRUCTION
                PERSONALITY_CONCISE -> PERSONALITY_CONCISE_INSTRUCTION
                else -> PERSONALITY_DEFAULT_INSTRUCTION
            }
            return if (extra.isEmpty()) base else "$base\n추가 지침(프리셋 말투를 유지하면서 함께 지킨다): $extra"
        }
    }
}
