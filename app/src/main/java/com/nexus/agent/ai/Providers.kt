package com.nexus.agent.ai

import org.json.JSONObject

enum class ApiKind { GEMINI, OPENAI }

/** 모델 하나의 정보 */
data class ModelInfo(
    val id: String,
    val label: String = id,
    val vision: Boolean = false,
    val free: Boolean? = null,
    val context: Int = 0,
    val note: String = "",
)

/** AI 제공업체 */
data class Provider(
    val id: String,
    val name: String,
    val kind: ApiKind,
    val baseUrl: String,
    val keyUrl: String,
    val freeNote: String,
    val defaultModels: List<ModelInfo>,
    val needsKey: Boolean = true,
    val custom: Boolean = false,
    val extraHeaders: Map<String, String> = emptyMap(),
)

/** 자동 전환 체인의 한 칸 */
data class ChainItem(
    val providerId: String,
    val modelId: String,
    val vision: Boolean,
    val enabled: Boolean = true,
) {
    val key: String get() = "$providerId/$modelId"

    fun toJson(): JSONObject = JSONObject()
        .put("p", providerId).put("m", modelId).put("v", vision).put("on", enabled)

    companion object {
        fun fromJson(o: JSONObject) = ChainItem(
            o.getString("p"), o.getString("m"), o.optBoolean("v"), o.optBoolean("on", true)
        )
    }
}

/** 사용자가 추가하는 OpenAI 호환 제공업체 (Cloudflare, 로컬 Ollama/LM Studio 등) */
data class CustomProvider(val id: String, val name: String, val baseUrl: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("base", baseUrl)

    fun toProvider() = Provider(
        id = id,
        name = name,
        kind = ApiKind.OPENAI,
        baseUrl = baseUrl.trimEnd('/'),
        keyUrl = "",
        freeNote = "직접 추가한 OpenAI 호환 주소입니다. 키가 필요 없는 서버(로컬 Ollama 등)는 키를 비워 두세요.",
        defaultModels = emptyList(),
        needsKey = false,
        custom = true,
    )

    companion object {
        fun fromJson(o: JSONObject) = CustomProvider(o.getString("id"), o.optString("name"), o.optString("base"))
    }
}

/**
 * 기본 제공업체 목록.
 *
 * 무료 한도는 2026년 12월에 여러 공개 자료를 비교해 정리한 값이고 자주 바뀐다.
 * 그래서 모델 이름은 앱에 고정하지 않고 각 회사 API 의 모델 목록을 불러와 고를 수 있게 했다.
 * 아래 기본 모델은 처음 실행했을 때 바로 쓸 수 있게 넣어 둔 출발점이다.
 */
object Providers {

    val presets: List<Provider> = listOf(
        Provider(
            id = "gemini",
            name = "Google Gemini",
            kind = ApiKind.GEMINI,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta",
            keyUrl = "https://aistudio.google.com/apikey",
            freeNote = "정확도가 가장 높고 화면 이미지 분석이 됩니다. 무료 한도는 프로젝트마다 다르며 AI Studio에서 확인합니다. " +
                "2026년 말 공개 자료 기준: Flash 하루 약 20회, Flash-Lite 하루 약 500회. " +
                "'-latest' 이름은 항상 최신 Flash/Flash-Lite 로 연결됩니다. 무료 등급 데이터는 Google 서비스 개선에 쓰일 수 있습니다.",
            defaultModels = listOf(
                ModelInfo("gemini-flash-latest", "Gemini Flash (최신)", vision = true, free = true),
                ModelInfo("gemini-flash-lite-latest", "Gemini Flash-Lite (최신)", vision = true, free = true),
                ModelInfo("gemini-pro-latest", "Gemini Pro (최신)", vision = true, free = false, note = "무료 한도 0일 수 있음"),
            ),
        ),
        Provider(
            id = "openrouter",
            name = "OpenRouter",
            kind = ApiKind.OPENAI,
            baseUrl = "https://openrouter.ai/api/v1",
            keyUrl = "https://openrouter.ai/keys",
            freeNote = "무료(:free) 모델을 여러 개 씁니다. 분당 20회, 하루 50회 (10달러를 한 번이라도 충전한 계정은 하루 1,000회). " +
                "'openrouter/free' 는 무료 모델 중 이미지·도구 등 요청에 맞는 것을 자동으로 고릅니다. 무료 모델은 자주 바뀝니다.",
            defaultModels = listOf(
                ModelInfo("openrouter/free", "OpenRouter 무료 자동 선택", vision = true, free = true),
            ),
            extraHeaders = mapOf("X-Title" to "NEXUS", "HTTP-Referer" to "https://github.com/nexus-agent"),
        ),
        Provider(
            id = "nvidia",
            name = "NVIDIA NIM",
            kind = ApiKind.OPENAI,
            baseUrl = "https://integrate.api.nvidia.com/v1",
            keyUrl = "https://build.nvidia.com/settings/api-keys",
            freeNote = "build.nvidia.com 무료 키. 분당 약 40회이고 하루 한도는 없다는 보고가 많아 많이 쓰기 좋습니다. " +
                "오픈 모델이 많으니 '모델 목록'으로 최신 이름을 확인하세요. 개발·시험 용도 약관입니다.",
            defaultModels = listOf(
                ModelInfo("meta/llama-4-maverick-17b-128e-instruct", "Llama 4 Maverick (비전)", vision = true, free = true),
                ModelInfo("openai/gpt-oss-120b", "gpt-oss-120b", vision = false, free = true),
            ),
        ),
        Provider(
            id = "groq",
            name = "Groq",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.groq.com/openai/v1",
            keyUrl = "https://console.groq.com/keys",
            freeNote = "응답이 매우 빠릅니다(텍스트 전용). 2026년 말 공개 자료 기준 모델별 분당 30회, 하루 1,000회, 분당 8천 토큰. " +
                "12월부터 하루 100회로 줄인다는 보고도 있어 콘솔의 Limits 페이지에서 확인하세요.",
            defaultModels = listOf(
                ModelInfo("openai/gpt-oss-120b", "gpt-oss-120b", vision = false, free = true),
                ModelInfo("openai/gpt-oss-20b", "gpt-oss-20b", vision = false, free = true),
            ),
        ),
        Provider(
            id = "mistral",
            name = "Mistral",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.mistral.ai/v1",
            keyUrl = "https://console.mistral.ai/api-keys",
            freeNote = "무료(Free) 모드는 한도가 낮습니다. 콘솔에서 데이터 학습 동의가 필요할 수 있습니다. 한국어가 무난합니다.",
            defaultModels = listOf(
                ModelInfo("mistral-medium-latest", "Mistral Medium (최신)", vision = true, free = true),
                ModelInfo("mistral-small-latest", "Mistral Small (최신)", vision = true, free = true),
            ),
        ),
        Provider(
            id = "cerebras",
            name = "Cerebras",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.cerebras.ai/v1",
            keyUrl = "https://cloud.cerebras.ai/",
            freeNote = "매우 빠릅니다. 2026년 말 기준 결제수단 등록 후 30일짜리 5달러 체험 크레딧 방식으로 바뀌었다는 보고가 있습니다.",
            defaultModels = listOf(
                ModelInfo("gpt-oss-120b", "gpt-oss-120b", vision = false, free = true),
            ),
        ),
    )

    /** 처음 설치했을 때의 자동 전환 순서: 정확도 높은 모델 → 한도 넉넉한 모델 → 빠른 모델 */
    fun recommendedChain(): List<ChainItem> = listOf(
        ChainItem("gemini", "gemini-flash-latest", vision = true),
        ChainItem("gemini", "gemini-flash-lite-latest", vision = true),
        ChainItem("openrouter", "openrouter/free", vision = true),
        ChainItem("nvidia", "meta/llama-4-maverick-17b-128e-instruct", vision = true),
        ChainItem("groq", "openai/gpt-oss-120b", vision = false),
        ChainItem("mistral", "mistral-medium-latest", vision = true),
        ChainItem("cerebras", "gpt-oss-120b", vision = false),
        ChainItem("nvidia", "openai/gpt-oss-120b", vision = false),
        ChainItem("groq", "openai/gpt-oss-20b", vision = false),
    )

    /** 이름으로 비전 지원 여부를 추정 (목록 API 가 알려 주지 않을 때) */
    fun guessVision(providerId: String, modelId: String): Boolean {
        val m = modelId.lowercase()
        if (providerId == "gemini") return m.startsWith("gemini") || m.contains("gemma-3") || m.contains("gemma-4")
        if (m == "openrouter/free") return true
        val hints = listOf(
            "vision", "-vl", "vl-", "/vl", "pixtral", "llava", "llama-4", "llama4", "scout", "maverick",
            "gemma-3", "gemma-4", "gemma3", "gemma4", "mistral-medium", "mistral-small", "omni", "kimi-vl",
            "nemotron-nano-vl", "internvl", "phi-4-multimodal", "-mm", "gpt-4o", "gpt-4.1", "gpt-5", "glm-4v", "glm-4.5v",
        )
        return hints.any { m.contains(it) }
    }
}
