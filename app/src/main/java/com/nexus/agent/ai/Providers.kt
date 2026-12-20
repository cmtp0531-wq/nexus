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
 * 처음 실행해도 바로 고를 수 있도록 주요 제공업체의 모델을 기본 카탈로그(defaultModels)로 넉넉히 넣어 둔다.
 * (합계 200종 이상 — 무료 모델만 100개가 넘는다)
 * 무료 한도와 모델 이름은 자주 바뀌므로, API 키를 넣고 '모델 목록 불러오기'를 누르면
 * 각 회사 API 의 실제 전체 목록(수백 개)을 받아와 그대로 보여 준다.
 */
object Providers {

    /** Cloudflare Workers AI 주소의 계정 자리표시자 — ModelCatalog 가 사용자 계정 ID 로 바꿔 준다 */
    const val CLOUDFLARE_ACCOUNT_PLACEHOLDER = "{account_id}"

    /** 1.0.40 — 태블릿 온디바이스 로컬 AI 제공업체 ID (API 키 없음 · 모델 파일이 있으면 사용 가능) */
    const val LOCAL_ONDEVICE_ID = "local-ondevice"

    /**
     * 1.0.40 — 온디바이스 로컬 AI 제공업체. [models] 는 기기에 설치된 로컬 모델 파일 목록.
     * ModelCatalog 가 항상 맨 앞에 붙이고, LocalLlmClient 가 실제 추론을 맡는다.
     */
    fun localOnDeviceProvider(models: List<ModelInfo>): Provider = Provider(
        id = LOCAL_ONDEVICE_ID,
        name = "온디바이스 로컬 AI",
        kind = ApiKind.OPENAI,
        baseUrl = "local://ondevice",
        keyUrl = "",
        freeNote = "인터넷이나 API 키 없이 태블릿 안에서만 모델을 실행합니다. 'AI 엔진' 화면의 '온디바이스 로컬 AI' 카드에서 .task 모델을 내려받거나 [파일 선택]으로 불러오세요.",
        defaultModels = models,
        needsKey = false,
        custom = false,
    )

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
                ModelInfo("gemini-flash-latest", "Gemini Flash (최신)", vision = true, free = true, context = 1048576),
                ModelInfo("gemini-flash-lite-latest", "Gemini Flash-Lite (최신)", vision = true, free = true, context = 1048576),
                ModelInfo("gemini-pro-latest", "Gemini Pro (최신)", vision = true, free = false, context = 1048576, note = "무료 한도 0일 수 있음"),
                ModelInfo("gemini-2.5-pro", "Gemini 2.5 Pro", vision = true, context = 1048576),
                ModelInfo("gemini-2.5-flash", "Gemini 2.5 Flash", vision = true, free = true, context = 1048576),
                ModelInfo("gemini-2.5-flash-lite", "Gemini 2.5 Flash-Lite", vision = true, free = true, context = 1048576),
                ModelInfo("gemini-2.0-flash", "Gemini 2.0 Flash", vision = true, free = true, context = 1048576),
                ModelInfo("gemini-2.0-flash-lite", "Gemini 2.0 Flash-Lite", vision = true, free = true, context = 1048576),
                ModelInfo("gemini-1.5-pro", "Gemini 1.5 Pro", vision = true, context = 2097152),
                ModelInfo("gemini-1.5-flash", "Gemini 1.5 Flash", vision = true, context = 1048576),
                ModelInfo("gemini-1.5-flash-8b", "Gemini 1.5 Flash-8B", vision = true, free = true, context = 1048576),
                ModelInfo("gemini-3-pro-preview", "Gemini 3 Pro (미리보기)", vision = true, context = 1048576),
                ModelInfo("gemini-3-flash-preview", "Gemini 3 Flash (미리보기)", vision = true, context = 1048576),
                ModelInfo("gemini-3.1-pro-preview", "Gemini 3.1 Pro (미리보기)", vision = true, context = 1048576),
                ModelInfo("gemini-3.1-flash-lite", "Gemini 3.1 Flash-Lite", vision = true, context = 1048576),
                ModelInfo("gemini-3.5-flash", "Gemini 3.5 Flash", vision = true, context = 1048576),
                ModelInfo("gemini-3.8-flash", "Gemini 3.8 Flash", vision = true, context = 1048576),
                // 1.0.36 — Google 코딩·에이전트 무료 티어 (스마트 모델 배정에서 코딩·에이전트 작업 우선)
                ModelInfo("gemini-4-hydrogen", "Gemini 4 Hydrogen (코딩·에이전트 무료)", vision = true, free = true, context = 1048576, note = "코딩·에이전트 특화"),
                ModelInfo("gemma-3-27b-it", "Gemma 3 27B", vision = true, free = true, context = 131072),
                ModelInfo("gemma-3-12b-it", "Gemma 3 12B", vision = true, free = true, context = 131072),
                ModelInfo("gemma-3-4b-it", "Gemma 3 4B", vision = true, free = true, context = 131072),
                ModelInfo("gemma-3-1b-it", "Gemma 3 1B", vision = true, free = true, context = 32768),
                ModelInfo("gemma-4-31b-it", "Gemma 4 31B", vision = true, free = true, context = 262144),
                ModelInfo("gemma-4-26b-a4b-it", "Gemma 4 26B A4B", vision = true, free = true, context = 262144),
            ),
        ),
        Provider(
            id = "openrouter",
            name = "OpenRouter",
            kind = ApiKind.OPENAI,
            baseUrl = "https://openrouter.ai/api/v1",
            keyUrl = "https://openrouter.ai/keys",
            freeNote = "무료(:free) 모델을 여러 개 씁니다. 분당 20회, 하루 50회 (10달러를 한 번이라도 충전한 계정은 하루 1,000회). " +
                "'openrouter/free' 는 무료 모델 중 이미지·도구 등 요청에 맞는 것을 자동으로 고릅니다. 무료 모델은 자주 바뀝니다. " +
                "기본 목록에 무료 모델 14종과 Claude·GPT·Gemini·Llama·DeepSeek·Qwen·Grok·Mistral 등 인기 유료 모델을 함께 넣어 두었고, " +
                "키를 넣고 새로 불러오면 실제 전체 목록(수백 개)을 볼 수 있습니다.",
            defaultModels = listOf(
                ModelInfo("openrouter/free", "Free Models Router", vision = true, free = true, context = 200000),
                ModelInfo("scaledown/toolcall-fast:free", "ScaleDown: Toolcall Fast (free)", vision = false, free = true, context = 100000),
                ModelInfo("~recursive/flint-latest:free", "Recursive: Flint Latest (free)", vision = false, free = true, context = 262144),
                ModelInfo("recursive/flint-v1.1:free", "Recursive: Flint 1.1 (free)", vision = false, free = true, context = 262144),
                ModelInfo("scaledown/toolcall:free", "ScaleDown: Toolcall (free)", vision = false, free = true, context = 1000000),
                ModelInfo("liquid/lfm-3-1.7b:free", "LiquidAI: LFM3-1.7B (free)", vision = false, free = true, context = 262144),
                ModelInfo("nvidia/nemotron-3.5-super-vl:free", "NVIDIA: Nemotron 3.5 Super VL (free)", vision = true, free = true, context = 1000000),
                ModelInfo("~z-ai/glm-latest:free", "Z.ai: GLM Latest (free)", vision = false, free = true, context = 1048576),
                ModelInfo("z-ai/glm-5.3:free", "Z.ai: GLM 5.3 (free)", vision = false, free = true, context = 1048576),
                ModelInfo("nvidia/nemotron-3.5-lightning:free", "NVIDIA: Nemotron 3.5 Lightning (free)", vision = false, free = true, context = 1000000),
                ModelInfo("nvidia/nemotron-3-ultra-550b-a55b:free", "NVIDIA: Nemotron 3 Ultra (free)", vision = false, free = true, context = 1000000),
                ModelInfo("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free", "NVIDIA: Nemotron 3 Nano Omni (free)", vision = true, free = true, context = 256000),
                ModelInfo("google/gemma-4-26b-a4b-it:free", "Google: Gemma 4 26B A4B (free)", vision = true, free = true, context = 262144),
                ModelInfo("google/gemma-4-31b-it:free", "Google: Gemma 4 31B (free)", vision = true, free = true, context = 262144),
                // ── 인기 유료 모델 (OpenRouter 경유) ──
                ModelInfo("openai/gpt-6.3-astra", "OpenAI: GPT-6.3 Astra", vision = true, free = false, context = 1050000),
                ModelInfo("openai/gpt-6.2-astra", "OpenAI: GPT-6.2 Astra", vision = true, free = false, context = 1050000),
                ModelInfo("openai/gpt-6.2-sol", "OpenAI: GPT-6.2 Sol", vision = true, free = false, context = 1050000),
                ModelInfo("openai/gpt-6.2-sol-pro", "OpenAI: GPT-6.2 Sol Pro", vision = true, free = false, context = 1050000),
                ModelInfo("openai/gpt-6.1-terra", "OpenAI: GPT-6.1 Terra", vision = true, free = false, context = 1050000),
                ModelInfo("openai/gpt-5.4", "OpenAI: GPT-5.4", vision = true, free = false, context = 1050000),
                ModelInfo("openai/gpt-5.4-mini", "OpenAI: GPT-5.4 Mini", vision = true, free = false, context = 400000),
                ModelInfo("openai/gpt-5.2", "OpenAI: GPT-5.2", vision = true, free = false, context = 400000),
                ModelInfo("openai/gpt-5.2-pro", "OpenAI: GPT-5.2 Pro", vision = true, free = false, context = 400000),
                ModelInfo("openai/gpt-5", "OpenAI: GPT-5", vision = true, free = false, context = 400000),
                ModelInfo("openai/gpt-5-mini", "OpenAI: GPT-5 Mini", vision = true, free = false, context = 400000),
                ModelInfo("openai/gpt-4.1", "OpenAI: GPT-4.1", vision = true, free = false, context = 1047576),
                ModelInfo("openai/gpt-4.1-mini", "OpenAI: GPT-4.1 Mini", vision = true, free = false, context = 1047576),
                ModelInfo("openai/gpt-4o", "OpenAI: GPT-4o", vision = true, free = false, context = 128000),
                ModelInfo("openai/gpt-4o-mini", "OpenAI: GPT-4o-mini", vision = true, free = false, context = 128000),
                ModelInfo("openai/gpt-oss-120b", "OpenAI: gpt-oss-120b", vision = false, free = false, context = 131072),
                ModelInfo("openai/gpt-oss-20b", "OpenAI: gpt-oss-20b", vision = false, free = false, context = 131072),
                ModelInfo("anthropic/claude-sonnet-5.5", "Anthropic: Claude Sonnet 5.5", vision = true, free = false, context = 1000000),
                ModelInfo("anthropic/claude-opus-5.5", "Anthropic: Claude Opus 5.5", vision = true, free = false, context = 1000000),
                ModelInfo("anthropic/claude-haiku-5.5", "Anthropic: Claude Haiku 5.5", vision = true, free = false, context = 1000000),
                ModelInfo("anthropic/claude-fable-5.2", "Anthropic: Claude Fable 5.2", vision = true, free = false, context = 1000000),
                ModelInfo("anthropic/claude-mythos-5.2", "Anthropic: Claude Mythos 5.2", vision = true, free = false, context = 1000000),
                ModelInfo("anthropic/claude-sonnet-4.6", "Anthropic: Claude Sonnet 4.6", vision = true, free = false, context = 1000000),
                ModelInfo("anthropic/claude-opus-4.8", "Anthropic: Claude Opus 4.8", vision = true, free = false, context = 1000000),
                ModelInfo("anthropic/claude-opus-4.5", "Anthropic: Claude Opus 4.5", vision = true, free = false, context = 200000),
                ModelInfo("anthropic/claude-sonnet-4.5", "Anthropic: Claude Sonnet 4.5", vision = true, free = false, context = 1000000),
                ModelInfo("google/gemini-4-neon", "Google: Gemini 4 Neon", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-4-hydrogen", "Google: Gemini 4 Hydrogen", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-4-carbon", "Google: Gemini 4 Carbon", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-4-argon", "Google: Gemini 4 Argon", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-3.8-flash", "Google: Gemini 3.8 Flash", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-3.5-flash", "Google: Gemini 3.5 Flash", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-3.1-pro-preview", "Google: Gemini 3.1 Pro Preview", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-2.5-pro-preview", "Google: Gemini 2.5 Pro Preview 06-05", vision = true, free = false, context = 1048576),
                ModelInfo("google/gemini-2.5-flash-lite", "Google: Gemini 2.5 Flash Lite", vision = true, free = false, context = 1048576),
                ModelInfo("meta/muse-ember-1.1", "Meta: Muse Ember 1.1", vision = true, free = false, context = 1048576),
                ModelInfo("meta/muse-wonder", "Meta: Muse Wonder", vision = true, free = false, context = 1048576),
                ModelInfo("meta/muse-spark-open", "Meta: Muse Spark Open", vision = true, free = false, context = 1048576),
                ModelInfo("meta-llama/llama-4-maverick", "Meta: Llama 4 Maverick", vision = true, free = false, context = 524288),
                ModelInfo("meta-llama/llama-4-scout", "Meta: Llama 4 Scout", vision = true, free = false, context = 1310720),
                ModelInfo("meta-llama/llama-3.3-70b-instruct", "Meta: Llama 3.3 70B Instruct", vision = false, free = false, context = 131072),
                ModelInfo("deepseek/deepseek-v4.1-flash", "DeepSeek: DeepSeek V4.1 Flash", vision = true, free = false, context = 1048576),
                ModelInfo("deepseek/deepseek-v3.2", "DeepSeek: DeepSeek V3.2", vision = false, free = false, context = 163840),
                ModelInfo("deepseek/deepseek-r1-0528", "DeepSeek: R1 0528", vision = false, free = false, context = 163840),
                ModelInfo("deepseek/deepseek-chat", "DeepSeek: DeepSeek V3", vision = false, free = false, context = 163840),
                ModelInfo("qwen/qwen3.8-max-prime", "Qwen: Qwen3.8 Max Prime", vision = true, free = false, context = 1000000),
                ModelInfo("qwen/qwen3.8-flash", "Qwen: Qwen3.8 Flash", vision = true, free = false, context = 1000000),
                ModelInfo("qwen/qwen3.8-27b", "Qwen: Qwen3.8 27B", vision = true, free = false, context = 1024000),
                ModelInfo("qwen/qwen4-max", "Qwen: Qwen4 Max", vision = true, free = false, context = 1000000),
                ModelInfo("qwen/qwen4-35b-a3b", "Qwen: Qwen4 35B A3B", vision = true, free = false, context = 1048576),
                ModelInfo("qwen/qwen3-coder-next", "Qwen: Qwen3 Coder Next", vision = false, free = false, context = 262144),
                ModelInfo("qwen/qwen3-vl-235b-a22b-instruct", "Qwen: Qwen3 VL 235B A22B Instruct", vision = true, free = false, context = 262144),
                ModelInfo("x-ai/grok-4.7", "SpaceXSI: Grok 4.7", vision = true, free = false, context = 500000),
                ModelInfo("x-ai/grok-4.5", "SpaceXSI: Grok 4.5", vision = true, free = false, context = 500000),
                ModelInfo("x-ai/grok-4.3", "SpaceXSI: Grok 4.3", vision = true, free = false, context = 1000000),
                ModelInfo("x-ai/grok-4.20", "SpaceXSI: Grok 4.20", vision = true, free = false, context = 2000000),
                ModelInfo("mistralai/mistral-large-4-0", "Mistral: Mistral Large 4", vision = true, free = false, context = 1048576),
                ModelInfo("mistralai/mistral-medium-3-5", "Mistral: Mistral Medium 3.5", vision = true, free = false, context = 262144),
                ModelInfo("mistralai/mistral-small-2603", "Mistral: Mistral Small 4", vision = true, free = false, context = 262144),
                ModelInfo("mistralai/pixtral-large-2502", "Mistral: Pixtral Large 2502", vision = true, free = false, context = 128000),
                ModelInfo("moonshotai/kimi-k3.1-pro", "MoonshotAI: Kimi K3.1 Pro", vision = true, free = false, context = 1048576),
                ModelInfo("moonshotai/kimi-k2.6", "MoonshotAI: Kimi K2.6", vision = true, free = false, context = 262144),
                ModelInfo("z-ai/glm-5.4", "Z.ai: GLM 5.4", vision = true, free = false, context = 1048576),
                ModelInfo("z-ai/glm-4.7", "Z.ai: GLM 4.7", vision = false, free = false, context = 202752),
                ModelInfo("z-ai/glm-5.3-flashx", "Z.ai: GLM 5.3 FlashX", vision = true, free = false, context = 1048576),
                ModelInfo("minimax/minimax-m4", "MiniMax: MiniMax M4", vision = true, free = false, context = 1000000),
                ModelInfo("minimax/minimax-m3.1-flash", "MiniMax: MiniMax M3.1 Flash", vision = true, free = false, context = 1048576),
                ModelInfo("cohere/command-a-plus", "Cohere: Command A+", vision = true, free = false, context = 192000),
                ModelInfo("amazon/ergo-1.0", "Amazon Ergo", vision = false, free = false, context = 1048576),
                ModelInfo("stepfun/step-5", "StepFun: Step 5", vision = true, free = false, context = 1048576),
                ModelInfo("xiaomi/mimo-v2.6-pro", "Xiaomi: MiMo-V2.6-Pro", vision = true, free = false, context = 1048576),
                ModelInfo("upstage/solar-pro4", "Upstage: Solar Pro 4", vision = false, free = false, context = 524288),
                ModelInfo("openrouter/auto", "Auto Router", vision = true, free = false, context = 2000000),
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
                ModelInfo("meta/llama-4-maverick-17b-128e-instruct", "Llama 4 Maverick (비전)", vision = true, free = true, context = 131072),
                ModelInfo("meta/llama-4-scout-17b-16e-instruct", "Llama 4 Scout (비전)", vision = true, free = true, context = 131072),
                ModelInfo("meta/llama-3.3-70b-instruct", "Llama 3.3 70B", free = true, context = 128000),
                ModelInfo("meta/llama-3.1-405b-instruct", "Llama 3.1 405B", free = true, context = 128000),
                ModelInfo("meta/llama-3.1-70b-instruct", "Llama 3.1 70B", free = true, context = 128000),
                ModelInfo("meta/llama-3.1-8b-instruct", "Llama 3.1 8B", free = true, context = 128000),
                ModelInfo("openai/gpt-oss-120b", "gpt-oss-120b", free = true, context = 131072),
                ModelInfo("openai/gpt-oss-20b", "gpt-oss-20b", free = true, context = 131072),
                ModelInfo("deepseek-ai/deepseek-r1", "DeepSeek R1", free = true, context = 163840),
                ModelInfo("deepseek-ai/deepseek-r1-distill-qwen-32b", "DeepSeek R1 Distill Qwen 32B", free = true, context = 131072),
                ModelInfo("deepseek-ai/deepseek-v3.1", "DeepSeek V3.1", free = true, context = 163840),
                ModelInfo("qwen/qwen3-235b-a22b", "Qwen3 235B A22B", free = true, context = 262144),
                ModelInfo("qwen/qwen3-32b", "Qwen3 32B", free = true, context = 131072),
                ModelInfo("qwen/qwq-32b", "QwQ 32B", free = true, context = 131072),
                ModelInfo("qwen/qwen4-35b-a3b", "Qwen4 35B A3B", vision = true, free = true, context = 1048576),
                ModelInfo("mistralai/mistral-large-2-instruct", "Mistral Large 2", free = true, context = 128000),
                ModelInfo("mistralai/mistral-small-3.1-24b-instruct-2503", "Mistral Small 3.1 24B", vision = true, free = true, context = 128000),
                ModelInfo("mistralai/mixtral-8x22b-instruct-v0.1", "Mixtral 8x22B", free = true, context = 65536),
                ModelInfo("google/gemma-3-12b-it", "Gemma 3 12B", vision = true, free = true, context = 131072),
                ModelInfo("google/gemma-3-4b-it", "Gemma 3 4B", vision = true, free = true, context = 131072),
                ModelInfo("google/gemma-2-27b-it", "Gemma 2 27B", free = true, context = 8192),
                ModelInfo("microsoft/phi-4-mini-instruct", "Phi-4 Mini", free = true, context = 131072),
                ModelInfo("nvidia/llama-3.3-nemotron-super-49b-v1.5", "Nemotron Super 49B v1.5", free = true, context = 131072),
                ModelInfo("nvidia/llama-3.1-nemotron-ultra-253b-v1", "Nemotron Ultra 253B", free = true, context = 131072),
                ModelInfo("nvidia/nemotron-3-nano-omni-30b-a3b-reasoning", "Nemotron 3 Nano Omni (비전)", vision = true, free = true, context = 262144),
                ModelInfo("nvidia/nemotron-3-ultra-550b-a55b", "Nemotron 3 Ultra 550B", free = true, context = 1000000),
                ModelInfo("nvidia/nemotron-3.5-bolt-e4b", "Nemotron 3.5 Bolt", free = true, context = 128000),
                ModelInfo("nvidia/nemotron-3.5-decision-8b", "Nemotron 3.5 Decision 8B", free = true, context = 128000),
                ModelInfo("nvidia/nemotron-3.5-lightning-30b-a3b", "Nemotron 3.5 Lightning 30B", free = true, context = 1000000),
                ModelInfo("nvidia/nemotron-3.5-super-vl-120b-a12b", "Nemotron 3.5 Super VL (비전)", vision = true, free = true, context = 131072),
                ModelInfo("nvidia/cosmos-reason2-8b", "Cosmos Reason2 8B", vision = true, free = true, context = 128000),
                ModelInfo("minimaxai/minimax-m3.1-flash", "MiniMax M3.1 Flash", vision = true, free = true, context = 1048576),
                ModelInfo("moonshotai/kimi-k3.1-pro", "Kimi K3.1 Pro", vision = true, free = true, context = 1048576),
                ModelInfo("z-ai/glm-5.3-flash", "GLM 5.3 Flash", free = true, context = 128000),
                ModelInfo("stepfun-ai/step-5-preview", "Step 5 (미리보기)", vision = true, free = true, context = 1048576),
                ModelInfo("thinkingmachines/inkling-2-mini", "Inkling 2 Mini", vision = true, free = true, context = 1048576),
                ModelInfo("thinkingmachines/inkling-2-small", "Inkling 2 Small", vision = true, free = true, context = 1048576),
                ModelInfo("poolside/laguna-xs-2.1", "Laguna XS 2.1", free = true, context = 128000),
                ModelInfo("perplexity-ai/pplx-decider-v1.3", "pplx-decider v1.3", free = true, context = 128000),
                ModelInfo("bigcode/starcoder2-15b", "StarCoder2 15B (코드)", free = true, context = 16384),
            ),
        ),
        Provider(
            id = "groq",
            name = "Groq",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.groq.com/openai/v1",
            keyUrl = "https://console.groq.com/keys",
            freeNote = "응답이 매우 빠릅니다(텍스트 전용). 2026년 말 공개 자료 기준 모델별 분당 30회, 하루 1,000회, 분당 8천 토큰. " +
                "12월부터 하루 100회로 줄인다는 보고도 있어 콘솔의 Limits 페이지에서 확인하세요. " +
                "음성(Whisper)·안전(Guard) 모델은 제외하고 채팅 모델만 넣었습니다.",
            defaultModels = listOf(
                ModelInfo("openai/gpt-oss-120b", "gpt-oss-120b", free = true, context = 131072),
                ModelInfo("openai/gpt-oss-20b", "gpt-oss-20b", free = true, context = 131072),
                ModelInfo("llama-3.3-70b-versatile", "Llama 3.3 70B Versatile", free = true, context = 131072),
                ModelInfo("llama-3.1-8b-instant", "Llama 3.1 8B Instant", free = true, context = 131072),
                ModelInfo("meta-llama/llama-4-maverick-17b-128e-instruct", "Llama 4 Maverick (비전)", vision = true, free = true, context = 131072),
                ModelInfo("meta-llama/llama-4-scout-17b-16e-instruct", "Llama 4 Scout (비전)", vision = true, free = true, context = 131072),
                ModelInfo("qwen/qwen3-32b", "Qwen3 32B", free = true, context = 131072),
                ModelInfo("qwen-qwq-32b", "QwQ 32B", free = true, context = 131072),
                ModelInfo("deepseek-r1-distill-llama-70b", "DeepSeek R1 Distill Llama 70B", free = true, context = 131072),
                ModelInfo("deepseek-r1-distill-qwen-32b", "DeepSeek R1 Distill Qwen 32B", free = true, context = 131072),
                ModelInfo("moonshotai/kimi-k2-instruct", "Kimi K2 Instruct", free = true, context = 131072),
                ModelInfo("llama-3.1-70b-versatile", "Llama 3.1 70B Versatile", free = true, context = 131072),
                ModelInfo("llama3-70b-8192", "Llama 3 70B", free = true, context = 8192),
                ModelInfo("llama3-8b-8192", "Llama 3 8B", free = true, context = 8192),
                ModelInfo("gemma2-9b-it", "Gemma 2 9B", free = true, context = 8192),
                ModelInfo("mistral-saba-24b", "Mistral Saba 24B", free = true, context = 32768),
                ModelInfo("compound-beta", "Compound Beta (검색·도구)", free = true, context = 131072),
                ModelInfo("compound-beta-mini", "Compound Beta Mini", free = true, context = 131072),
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
                ModelInfo("mistral-large-latest", "Mistral Large (최신)", vision = true, context = 262144),
                ModelInfo("mistral-medium-latest", "Mistral Medium (최신)", vision = true, free = true, context = 262144),
                ModelInfo("mistral-small-latest", "Mistral Small (최신)", vision = true, free = true, context = 262144),
                ModelInfo("mistral-large-2512", "Mistral Large 3 2512", vision = true, context = 262144),
                ModelInfo("mistral-medium-3-5", "Mistral Medium 3.5", vision = true, context = 262144),
                ModelInfo("mistral-small-2603", "Mistral Small 4", vision = true, context = 262144),
                ModelInfo("pixtral-large-latest", "Pixtral Large (비전)", vision = true, context = 128000),
                ModelInfo("pixtral-12b-latest", "Pixtral 12B (비전)", vision = true, free = true, context = 128000),
                ModelInfo("ministral-8b-latest", "Ministral 8B", free = true, context = 128000),
                ModelInfo("ministral-3b-latest", "Ministral 3B", free = true, context = 128000),
                ModelInfo("codestral-latest", "Codestral (코드)", context = 256000),
                ModelInfo("open-mistral-nemo", "Mistral Nemo", free = true, context = 128000),
                ModelInfo("magistral-medium-latest", "Magistral Medium (추론)", context = 128000),
                ModelInfo("magistral-small-latest", "Magistral Small (추론)", free = true, context = 128000),
                ModelInfo("devstral-medium-latest", "Devstral Medium (코드)", context = 128000),
                ModelInfo("devstral-small-latest", "Devstral Small (코드)", free = true, context = 128000),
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
                ModelInfo("gpt-oss-120b", "gpt-oss-120b", free = true, context = 131072),
                ModelInfo("llama-3.3-70b", "Llama 3.3 70B", free = true, context = 131072),
                ModelInfo("llama3.1-8b", "Llama 3.1 8B", free = true, context = 131072),
                ModelInfo("llama-4-maverick-17b-128e-instruct", "Llama 4 Maverick (비전)", vision = true, free = true, context = 131072),
                ModelInfo("llama-4-scout-17b-16e-instruct", "Llama 4 Scout (비전)", vision = true, free = true, context = 131072),
                ModelInfo("qwen-3-32b", "Qwen3 32B", free = true, context = 131072),
                ModelInfo("qwen-3-235b-a22b-instruct-2507", "Qwen3 235B Instruct 2507", free = true, context = 131072),
                ModelInfo("qwen-3-235b-a22b-thinking-2507", "Qwen3 235B Thinking 2507", free = true, context = 131072),
                ModelInfo("zai-glm-4.6", "GLM 4.6", free = true, context = 131072),
                ModelInfo("deepseek-r1-distill-llama-70b", "DeepSeek R1 Distill Llama 70B", free = true, context = 131072),
            ),
        ),
        Provider(
            id = "zai",
            name = "Z.ai (GLM)",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.z.ai/api/paas/v4",
            keyUrl = "https://z.ai/manage-apikey/apikey-list",
            freeNote = "중국 Zhipu 의 GLM 시리즈입니다. 한국어가 무난하고 GLM-4.5-Flash·GLM-4.7-Flash 같은 Flash 모델은 무료로 열려 있습니다. " +
                "유료 모델은 z.ai 콘솔의 크레딧이 필요합니다.",
            defaultModels = listOf(
                ModelInfo("glm-4.7", "GLM-4.7", context = 202752),
                ModelInfo("glm-4.7-flash", "GLM-4.7 Flash", free = true, context = 131072),
                ModelInfo("glm-4.6", "GLM-4.6", context = 202752),
                ModelInfo("glm-4.6v", "GLM-4.6V (비전)", vision = true, context = 131072),
                ModelInfo("glm-4.5", "GLM-4.5", context = 131072),
                ModelInfo("glm-4.5-air", "GLM-4.5 Air", context = 131072),
                ModelInfo("glm-4.5-airx", "GLM-4.5 AirX (빠름)", context = 131072),
                ModelInfo("glm-4.5-flash", "GLM-4.5 Flash", free = true, context = 131072),
                ModelInfo("glm-4.5v", "GLM-4.5V (비전)", vision = true, context = 65536),
                ModelInfo("glm-4-plus", "GLM-4 Plus", context = 128000),
                ModelInfo("glm-4-air", "GLM-4 Air", context = 128000),
                ModelInfo("glm-4-flash", "GLM-4 Flash", free = true, context = 128000),
                ModelInfo("glm-4v-plus", "GLM-4V Plus (비전)", vision = true, context = 8192),
                ModelInfo("glm-4v-flash", "GLM-4V Flash (비전)", vision = true, free = true, context = 8192),
            ),
        ),
        Provider(
            id = "cloudflare",
            name = "Cloudflare Workers AI",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.cloudflare.com/client/v4/accounts/" + CLOUDFLARE_ACCOUNT_PLACEHOLDER + "/ai/v1",
            keyUrl = "https://dash.cloudflare.com/profile/api-tokens",
            freeNote = "Cloudflare 대시보드에서 'Workers AI 읽기' 권한이 있는 API 토큰을 만들고, 아래에 Cloudflare 계정 ID(32자리)를 넣어야 동작합니다. " +
                "하루 무료 뉴런(neuron) 한도가 있어 개인용으로 무료로 쓰기 좋습니다.",
            defaultModels = listOf(
                ModelInfo("@cf/meta/llama-3.3-70b-instruct-fp8-fast", "Llama 3.3 70B Instruct (fast)", free = true, context = 131072),
                ModelInfo("@cf/meta/llama-3.1-8b-instruct", "Llama 3.1 8B Instruct", free = true, context = 131072),
                ModelInfo("@cf/meta/llama-3.2-3b-instruct", "Llama 3.2 3B Instruct", free = true, context = 131072),
                ModelInfo("@cf/meta/llama-3.2-1b-instruct", "Llama 3.2 1B Instruct", free = true, context = 131072),
                ModelInfo("@cf/meta/llama-4-scout-17b-16e-instruct", "Llama 4 Scout (비전)", vision = true, free = true, context = 131072),
                ModelInfo("@cf/meta/llama-3.2-11b-vision-instruct", "Llama 3.2 11B Vision (비전)", vision = true, free = true, context = 131072),
                ModelInfo("@cf/qwen/qwen2.5-coder-32b-instruct", "Qwen2.5 Coder 32B (코드)", free = true, context = 32768),
                ModelInfo("@cf/qwen/qwq-32b", "QwQ 32B", free = true, context = 131072),
                ModelInfo("@cf/qwen/qwen3-30b-a3b-fp8", "Qwen3 30B A3B", free = true, context = 131072),
                ModelInfo("@cf/deepseek-ai/deepseek-r1-distill-qwen-32b", "DeepSeek R1 Distill Qwen 32B", free = true, context = 131072),
                ModelInfo("@cf/google/gemma-3-12b-it", "Gemma 3 12B (비전)", vision = true, free = true, context = 131072),
                ModelInfo("@cf/mistral/mistral-7b-instruct-v0.3", "Mistral 7B Instruct", free = true, context = 32768),
                ModelInfo("@cf/openai/gpt-oss-120b", "gpt-oss-120b", free = true, context = 131072),
                ModelInfo("@cf/openai/gpt-oss-20b", "gpt-oss-20b", free = true, context = 131072),
            ),
        ),
        Provider(
            id = "openai",
            name = "OpenAI",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.openai.com/v1",
            keyUrl = "https://platform.openai.com/api-keys",
            freeNote = "OpenAI 유료 API 입니다. 크레딧을 충전한 계정의 키가 필요하며 무료 등급은 없습니다. GPT·o 시리즈를 모두 넣어 두었습니다.",
            defaultModels = listOf(
                ModelInfo("gpt-5.5", "GPT-5.5", vision = true, free = false, context = 1050000),
                ModelInfo("gpt-5.5-pro", "GPT-5.5 Pro", vision = true, free = false, context = 1050000),
                ModelInfo("gpt-5.4", "GPT-5.4", vision = true, free = false, context = 1050000),
                ModelInfo("gpt-5.4-mini", "GPT-5.4 Mini", vision = true, free = false, context = 400000),
                ModelInfo("gpt-5.4-nano", "GPT-5.4 Nano", vision = true, free = false, context = 400000),
                ModelInfo("gpt-5.4-pro", "GPT-5.4 Pro", vision = true, free = false, context = 1050000),
                ModelInfo("gpt-5.2", "GPT-5.2", vision = true, free = false, context = 400000),
                ModelInfo("gpt-5.2-pro", "GPT-5.2 Pro", vision = true, free = false, context = 400000),
                ModelInfo("gpt-5.1", "GPT-5.1", vision = true, free = false, context = 400000),
                ModelInfo("gpt-5", "GPT-5", vision = true, free = false, context = 400000),
                ModelInfo("gpt-5-mini", "GPT-5 Mini", vision = true, free = false, context = 400000),
                ModelInfo("gpt-5-nano", "GPT-5 Nano", vision = true, free = false, context = 400000),
                ModelInfo("gpt-4.1", "GPT-4.1", vision = true, free = false, context = 1047576),
                ModelInfo("gpt-4.1-mini", "GPT-4.1 Mini", vision = true, free = false, context = 1047576),
                ModelInfo("gpt-4.1-nano", "GPT-4.1 Nano", vision = true, free = false, context = 1047576),
                ModelInfo("gpt-4o", "GPT-4o", vision = true, free = false, context = 128000),
                ModelInfo("gpt-4o-mini", "GPT-4o mini", vision = true, free = false, context = 128000),
                ModelInfo("chatgpt-4o-latest", "ChatGPT-4o (최신)", vision = true, free = false, context = 128000),
                ModelInfo("gpt-4-turbo", "GPT-4 Turbo", vision = true, free = false, context = 128000),
                ModelInfo("o1", "o1", vision = true, free = false, context = 200000),
                ModelInfo("o1-mini", "o1 mini", free = false, context = 128000),
                ModelInfo("o1-pro", "o1 Pro", free = false, context = 200000),
                ModelInfo("o3", "o3", vision = true, free = false, context = 200000),
                ModelInfo("o3-mini", "o3 mini", free = false, context = 200000),
                ModelInfo("o3-pro", "o3 Pro", vision = true, free = false, context = 200000),
                ModelInfo("o4-mini", "o4 mini", vision = true, free = false, context = 200000),
            ),
        ),
        Provider(
            id = "anthropic",
            name = "Anthropic (Claude)",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.anthropic.com/v1",
            keyUrl = "https://console.anthropic.com/settings/keys",
            freeNote = "Anthropic 의 OpenAI 호환 주소(/v1/chat/completions)로 연결합니다. Claude 는 유료 API 이며 크레딧을 충전한 키가 필요합니다. " +
                "긴 문맥과 코드·글쓰기에 강합니다.",
            defaultModels = listOf(
                ModelInfo("claude-sonnet-5-5", "Claude Sonnet 5.5", vision = true, context = 1000000),
                ModelInfo("claude-opus-5-5", "Claude Opus 5.5", vision = true, context = 1000000),
                ModelInfo("claude-haiku-5-5", "Claude Haiku 5.5", vision = true, context = 1000000),
                ModelInfo("claude-sonnet-4-6", "Claude Sonnet 4.6", vision = true, context = 1000000),
                ModelInfo("claude-opus-4-8", "Claude Opus 4.8", vision = true, context = 1000000),
                ModelInfo("claude-opus-4-7", "Claude Opus 4.7", vision = true, context = 1000000),
                ModelInfo("claude-opus-4-6", "Claude Opus 4.6", vision = true, context = 1000000),
                ModelInfo("claude-opus-4-5", "Claude Opus 4.5", vision = true, context = 200000),
                ModelInfo("claude-sonnet-4-5", "Claude Sonnet 4.5", vision = true, context = 1000000),
                ModelInfo("claude-haiku-4-5", "Claude Haiku 4.5", vision = true, context = 200000),
                ModelInfo("claude-opus-4-1", "Claude Opus 4.1", vision = true, context = 200000),
                ModelInfo("claude-opus-4-20250514", "Claude Opus 4", vision = true, context = 200000),
                ModelInfo("claude-sonnet-4-20250514", "Claude Sonnet 4", vision = true, context = 200000),
                ModelInfo("claude-3-7-sonnet-latest", "Claude 3.7 Sonnet", vision = true, context = 200000),
                ModelInfo("claude-3-5-sonnet-latest", "Claude 3.5 Sonnet", vision = true, context = 200000),
                ModelInfo("claude-3-5-haiku-latest", "Claude 3.5 Haiku", vision = true, context = 200000),
            ),
            extraHeaders = mapOf("anthropic-version" to "2023-06-01"),
        ),
        Provider(
            id = "deepseek",
            name = "DeepSeek",
            kind = ApiKind.OPENAI,
            baseUrl = "https://api.deepseek.com/v1",
            keyUrl = "https://platform.deepseek.com/api_keys",
            freeNote = "가격이 아주 저렴한 유료 API 입니다(가입·충전 크레딧). deepseek-chat 은 빠른 일반 대화, deepseek-reasoner 는 깊게 생각하는 추론 모델입니다. " +
                "한국어도 무난합니다.",
            defaultModels = listOf(
                ModelInfo("deepseek-chat", "DeepSeek V3 (deepseek-chat)", free = false, context = 131072),
                ModelInfo("deepseek-reasoner", "DeepSeek R1 (deepseek-reasoner)", free = false, context = 131072, note = "생각 과정을 거치는 추론 모델"),
            ),
        ),
    )

    /** 처음 설치했을 때의 자동 전환 순서: 정확도 높은 모델 → 한도 넉넉한 모델 → 빠른 모델 */
    fun recommendedChain(): List<ChainItem> = listOf(
        ChainItem("gemini", "gemini-flash-latest", vision = true),
        ChainItem("gemini", "gemini-flash-lite-latest", vision = true),
        // 1.0.36 — 코딩·에이전트 무료 티어 / 코딩 전용( Mistral Codestral )을 기본·추천 프리셋에 넣는다
        ChainItem("gemini", "gemini-4-hydrogen", vision = true),
        ChainItem("openrouter", "openrouter/free", vision = true),
        ChainItem("nvidia", "meta/llama-4-maverick-17b-128e-instruct", vision = true),
        ChainItem("groq", "openai/gpt-oss-120b", vision = false),
        ChainItem("mistral", "codestral-latest", vision = false),
        ChainItem("mistral", "mistral-medium-latest", vision = true),
        ChainItem("cerebras", "gpt-oss-120b", vision = false),
        ChainItem("nvidia", "openai/gpt-oss-120b", vision = false),
        ChainItem("groq", "openai/gpt-oss-20b", vision = false),
    )

    /** 기본 카탈로그 전체 모델 수 (테스트·안내용) */
    val defaultModelCount: Int get() = presets.sumOf { it.defaultModels.size }

    /** 이름으로 비전 지원 여부를 추정 (목록 API 가 알려 주지 않을 때) */
    fun guessVision(providerId: String, modelId: String): Boolean {
        if (providerId == LOCAL_ONDEVICE_ID) return false
        val m = modelId.lowercase()
        if (providerId == "gemini") return m.startsWith("gemini") || m.contains("gemma-3") || m.contains("gemma-4")
        if (m == "openrouter/free") return true
        val hints = listOf(
            "vision", "-vl", "vl-", "/vl", "pixtral", "llava", "llama-4", "llama4", "scout", "maverick",
            "gemma-3", "gemma-4", "gemma3", "gemma4", "mistral-medium", "mistral-small", "mistral-large",
            "omni", "kimi-vl", "nemotron-nano-vl", "nemotron-3.5-super-vl", "internvl", "phi-4-multimodal",
            "-mm", "gpt-4o", "gpt-4.1", "gpt-5", "gpt-6", "o3", "o4", "claude", "glm-4v", "glm-4.5v", "glm-4.6v",
            "glm-5", "gemini-", "qwen3-vl", "qwen4", "qwen3.8", "muse-", "inkling", "cosmos-reason", "step-5",
            "minimax-m",
        )
        return hints.any { m.contains(it) }
    }
}
