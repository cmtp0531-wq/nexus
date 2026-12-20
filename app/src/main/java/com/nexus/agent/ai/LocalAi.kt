package com.nexus.agent.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** 1.0.40 — PC 로컬 AI 프리셋 (Ollama · LM Studio) 한 칸 */
data class LocalAiPreset(
    val id: String,
    val label: String,
    val port: Int,
    val serverName: String,
    val hint: String,
)

/**
 * 1.0.40 — PC 로컬 AI (Ollama · LM Studio) 원터치 연동용 순수 로직.
 * Android 의존성이 없어 단위 테스트로 그대로 검증하고, 화면(ModelsScreen)과 라우터가 함께 쓴다.
 */
object LocalAiPresets {
    const val OLLAMA = "ollama"
    const val LMSTUDIO = "lmstudio"
    const val CUSTOM = "custom"

    const val OLLAMA_PORT = 11434
    const val LMSTUDIO_PORT = 1234

    val presets: List<LocalAiPreset> = listOf(
        LocalAiPreset(
            id = OLLAMA, label = "Ollama (11434)", port = OLLAMA_PORT, serverName = "PC Ollama",
            hint = "PC 에서 `OLLAMA_HOST=0.0.0.0 ollama serve` 로 실행하고 `ollama pull qwen3:4b` 처럼 모델을 받아 두면 태블릿에서 접속할 수 있어요. 같은 Wi‑Fi 여야 합니다.",
        ),
        LocalAiPreset(
            id = LMSTUDIO, label = "LM Studio (1234)", port = LMSTUDIO_PORT, serverName = "PC LM Studio",
            hint = "LM Studio → Developer → Local Server 시작(포트 1234), 네트워크에서 접속 허용(같은 네트워크 기기 허용)을 켜세요.",
        ),
    )

    fun portFor(presetId: String): Int? = presets.firstOrNull { it.id == presetId }?.port

    fun nameFor(presetId: String): String = presets.firstOrNull { it.id == presetId }?.serverName ?: "PC 로컬 AI"

    fun hintFor(presetId: String): String =
        presets.firstOrNull { it.id == presetId }?.hint
            ?: "OpenAI 호환 서버라면 `http://주소:포트/v1` 형식으로 입력하세요 (예: http://192.168.0.10:8000/v1)."

    /**
     * 사용자가 적은 주소를 OpenAI 호환 기본 주소(…/v1)로 다듬는다.
     *  - 스킴이 없으면 http:// 를 붙인다
     *  - 프리셋(Ollama/LM Studio)이고 포트를 생략했으면 그 프리셋의 기본 포트를 붙인다
     *  - 끝이 /v1 이 아니면 /v1 을 붙인다
     */
    fun resolveBaseUrl(raw: String, presetId: String): String {
        var t = raw.trim()
        if (t.isEmpty()) return ""
        // 주소에 공백이 있으면 잘라 낸다
        t = t.substringBefore(' ').trim()
        if (!t.startsWith("http://") && !t.startsWith("https://")) t = "http://$t"
        t = t.trimEnd('/')
        val schemeEnd = t.indexOf("://") + 3
        val afterScheme = t.substring(schemeEnd)
        val slash = afterScheme.indexOf('/')
        var hostPart = if (slash >= 0) afterScheme.substring(0, slash) else afterScheme
        val pathPart = if (slash >= 0) afterScheme.substring(slash) else ""
        val hasPort = Regex(":\\d+$").containsMatchIn(hostPart)
        if (!hasPort && hostPart.isNotBlank()) {
            val port = when (presetId) {
                OLLAMA -> OLLAMA_PORT
                LMSTUDIO -> LMSTUDIO_PORT
                else -> null
            }
            if (port != null) hostPart = "$hostPart:$port"
        }
        t = t.substring(0, schemeEnd) + hostPart + pathPart
        if (!t.endsWith("/v1")) t += "/v1"
        return t
    }

    /** 같은 서버 주소를 여러 번 저장해도 제공업체가 중복으로 생기지 않게 주소에서 고정 ID 를 만든다. */
    fun providerIdFor(baseUrl: String): String {
        val h = baseUrl.trim().lowercase().hashCode()
        return "custom_local_" + Integer.toHexString(h).replace("-", "n")
    }

    fun displayName(presetId: String, baseUrl: String): String = when (presetId) {
        OLLAMA -> "PC Ollama"
        LMSTUDIO -> "PC LM Studio"
        else -> {
            val host = baseUrl.substringAfter("://").substringBefore('/').substringBefore(':')
            if (host.isBlank()) "PC 로컬 AI" else "PC 로컬 AI ($host)"
        }
    }

    /** /v1/models 응답(OpenAI 호환: data[].id, Ollama: models[].name)에서 채팅 모델 ID 만 뽑는다. */
    fun parseModelIds(json: String): List<String> {
        val root = runCatching { JSONObject(json) }.getOrNull() ?: return emptyList()
        val arr: JSONArray = root.optJSONArray("data") ?: root.optJSONArray("models") ?: return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").ifBlank { o.optString("name") }.trim()
            if (id.isBlank()) continue
            val lower = id.lowercase()
            if (listOf("embed", "whisper", "tts", "rerank", "moderation").any { lower.contains(it) }) continue
            if (out.none { it == id }) out += id
        }
        return out
    }

    /**
     * PC 로컬 서버의 /v1/models 를 조회한다. 실패하면 원인을 담은 IOException 을 던진다.
     * (앱 공용 http 는 callTimeout 120초라 로컬 서버 확인용으로는 짧게 따로 만든다)
     */
    suspend fun fetchModels(client: OkHttpClient, baseUrl: String): List<String> = withContext(Dispatchers.IO) {
        val shortClient = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url("${baseUrl.trimEnd('/')}/models").get().build()
        try {
            shortClient.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} ${text.take(80)}")
                val ids = parseModelIds(text)
                if (ids.isEmpty()) throw IOException("응답은 받았지만 채팅 모델이 없습니다. PC에서 모델을 먼저 받아 두세요.")
                ids
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e.message ?: e.javaClass.simpleName)
        }
    }

    /** 연결 실패 시 보여 줄 한국어 안내 */
    fun failureHint(presetId: String): String = when (presetId) {
        OLLAMA -> "연결 실패 — PC 와 태블릿이 같은 Wi‑Fi 인지, PC 에서 Ollama 가 `OLLAMA_HOST=0.0.0.0` 으로 실행 중인지 확인하세요."
        LMSTUDIO -> "연결 실패 — LM Studio 의 Local Server 가 켜져 있고 '같은 네트워크의 다른 기기에서 접속 허용'이 켜져 있는지 확인하세요."
        else -> "연결 실패 — 주소와 포트가 맞는지, 같은 Wi‑Fi 인지 확인하세요."
    }
}
