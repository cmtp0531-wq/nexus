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
        get() = p.getInt("max_steps", 30)
        set(v) { p.edit().putInt("max_steps", v.coerceIn(3, 100)).apply(); bump() }

    /** 비전 모델일 때 화면 캡처 이미지를 함께 보낼지 */
    var sendScreenshot: Boolean
        get() = p.getBoolean("send_screenshot", true)
        set(v) { p.edit().putBoolean("send_screenshot", v).apply(); bump() }

    /** 행동 후 화면이 바뀌기를 기다리는 최소 시간 (ms) */
    var settleMs: Int
        get() = p.getInt("settle_ms", 600)
        set(v) { p.edit().putInt("settle_ms", v.coerceIn(100, 5000)).apply(); bump() }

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
}
