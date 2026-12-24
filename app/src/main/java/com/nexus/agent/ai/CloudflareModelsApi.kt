package com.nexus.agent.ai

import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.0.70 — Cloudflare Workers AI 모델 목록 (공식 모델 검색 API).
 *
 * OpenAI 호환 경로 `…/accounts/{account_id}/ai/v1` 은 `POST /chat/completions` 만 지원하고
 * `GET /models` 를 지원하지 않아(HTTP 405 · code 7001 "GET not supported for requested URI.")
 * 모델 목록을 불러올 수 없었다.
 *
 * 그래서 Cloudflare 공식 모델 검색 API
 *   `GET https://api.cloudflare.com/client/v4/accounts/{account_id}/ai/models/search?task=Text%20Generation&per_page=100[&page=N]`
 * 로 요청하고 응답 `{ "success": true, "result": [ { "name": "@cf/...", "description": "...", "task": {...}, "properties": [...] } ] }`
 * 를 [ModelInfo] 목록으로 파싱한다.
 *
 * 네트워크와 분리된 순수 함수만 둬서 단위 테스트로 검증한다.
 */
object CloudflareModelsApi {

    const val TASK_TEXT_GENERATION = "Text Generation"
    const val PER_PAGE = 100
    const val MAX_PAGES = 10
    private const val ENCODED_TASK = "Text%20Generation"

    /** `https://api.cloudflare.com/client/v4/accounts/{account_id}/…` 앞부분만 뽑는다 */
    private val ACCOUNT_ROOT = Regex("^(https?://[^/]+/client/v4/accounts/[^/]+)($|/.*)", RegexOption.IGNORE_CASE)

    /** 이 제공업체가 Cloudflare Workers AI 인가 (기본 제공업체 id 또는 Cloudflare 계정 주소) */
    fun isCloudflare(p: Provider): Boolean = p.id == "cloudflare" || isCloudflareUrl(p.baseUrl)

    fun isCloudflareUrl(baseUrl: String): Boolean {
        val u = baseUrl.trim().lowercase()
        return u.contains("api.cloudflare.com/client/v4/accounts/") && u.contains("/ai")
    }

    /** 계정 루트 주소: `…/accounts/{account_id}` (끝에 `/ai/v1` 등이 붙어 있어도 잘라 낸다) */
    fun accountRoot(baseUrl: String): String {
        val t = baseUrl.trim().trimEnd('/')
        val m = ACCOUNT_ROOT.find(t)
        if (m != null) return m.groupValues[1].trimEnd('/')
        return t.substringBefore("/ai/").substringBefore("/ai").trimEnd('/')
    }

    /**
     * 모델 검색 API 주소.
     *  - `…/ai/v1` → `…/ai/models/search?task=Text%20Generation&per_page=100`
     *  - [page] 가 2 이상이면 `&page=N` 을 붙여 다음 페이지를 받는다 (1페이지는 page 파라미터 없이 기본값 1)
     */
    fun searchUrl(baseUrl: String, page: Int = 0, perPage: Int = PER_PAGE): String {
        val base = "${accountRoot(baseUrl)}/ai/models/search?task=$ENCODED_TASK&per_page=$perPage"
        return if (page >= 2) "$base&page=$page" else base
    }

    private fun parseRoot(json: String): JSONObject? = runCatching { JSONObject(json) }.getOrNull()

    /** 응답의 모델 배열 (`result`, 없으면 대체 형식 `data`) */
    private fun resultArray(json: String): JSONArray? {
        val root = parseRoot(json) ?: return null
        root.optJSONArray("result")?.let { return it }
        return root.optJSONArray("data")
    }

    /** 이번 페이지에 서버가 실제로 돌려준 원본 모델 수 (페이지 종료 판단에 쓴다) */
    fun resultCount(json: String): Int = resultArray(json)?.length() ?: 0

    /** HTTP 200 이어도 `success:false` 인 오류 응답인가 */
    fun isErrorResponse(json: String): Boolean {
        val root = parseRoot(json) ?: return false
        return root.has("success") && !root.optBoolean("success", true)
    }

    /** `errors: [{ code, message }]` 를 한 줄로 요약 */
    fun errorMessage(json: String): String? {
        val root = parseRoot(json) ?: return null
        val errs = root.optJSONArray("errors") ?: return null
        val parts = (0 until errs.length()).mapNotNull { i ->
            val e = errs.optJSONObject(i) ?: return@mapNotNull null
            val msg = e.optString("message").trim()
            val code = e.optInt("code", 0)
            when {
                msg.isNotBlank() && code != 0 -> "$msg (code $code)"
                msg.isNotBlank() -> msg
                code != 0 -> "code $code"
                else -> null
            }
        }
        return parts.joinToString("; ").takeIf { it.isNotBlank() }
    }

    /**
     * `/ai/models/search` 응답 JSON → [ModelInfo] 목록.
     *  - 빈 목록 · 깨진 JSON · `success:false` 오류 응답 → 빈 목록
     *  - `name` 이 비어 있는 항목은 건너뛴다
     *  - Text Generation 이 아닌 task(다른 task 가 섞여 온 경우)와 채팅에 쓸 수 없는 모델(임베딩·리랭크·음성·이미지)은 뺀다
     *  - [defaults] 에 같은 id 가 있으면 그 라벨을 우선 쓴다
     */
    fun parseSearchResponse(json: String, defaults: List<ModelInfo> = emptyList()): List<ModelInfo> {
        if (isErrorResponse(json)) return emptyList()
        val arr = resultArray(json) ?: return emptyList()
        val out = LinkedHashMap<String, ModelInfo>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("name").trim()
            if (id.isBlank()) continue
            if (!isTextGeneration(o)) continue
            if (isNonChat(id)) continue
            if (!out.containsKey(id)) out[id] = toModelInfo(o, id, defaults)
        }
        return out.values.toList()
    }

    private fun isTextGeneration(o: JSONObject): Boolean {
        val task = o.optJSONObject("task")?.optString("name")?.trim().orEmpty()
        if (task.isBlank()) return true
        return task.equals(TASK_TEXT_GENERATION, ignoreCase = true)
    }

    private fun isNonChat(id: String): Boolean {
        val lower = id.lowercase()
        return NON_CHAT_KEYS.any { lower.contains(it) }
    }

    private val NON_CHAT_KEYS = listOf(
        "embedding", "bge-", "rerank", "whisper", "tts", "stable-diffusion", "flux", "guard",
        "text-to-image", "text_to_image", "automatic-speech", "melotts",
    )

    private fun toModelInfo(o: JSONObject, id: String, defaults: List<ModelInfo>): ModelInfo {
        val description = o.optString("description").trim()
        val props = propertiesOf(o)
        val propVision = props["vision"]?.let { propFlag(it) }
        val propText = props.entries.joinToString(" ") { (k, v) -> "$k ${valueText(v)}" }
        val hay = "$id $description $propText".lowercase()
        val vision = propVision ?: VISION_KEYS.any { hay.contains(it) }
        val context = propInt(props["context_window"]) ?: propInt(props["context_length"]) ?: propInt(props["max_context_length"]) ?: 0
        val beta = props["beta"]?.let { propFlag(it) } == true
        val note = buildString {
            append(description.take(120))
            if (beta) {
                if (isNotEmpty()) append(" · ")
                append("베타")
            }
        }
        val matched = defaults.firstOrNull { it.id == id }
        return ModelInfo(
            id = id,
            label = matched?.label ?: prettyLabel(id),
            vision = vision,
            free = true, // Workers AI 는 하루 무료 뉴런(neuron) 한도 안에서 무료로 쓸 수 있다
            context = context,
            note = note,
        )
    }

    /** properties: [{ "property_id": "vision", "value": "true" }, …] → 맵 */
    private fun propertiesOf(o: JSONObject): Map<String, Any?> {
        val arr = o.optJSONArray("properties") ?: return emptyMap()
        val map = LinkedHashMap<String, Any?>()
        for (i in 0 until arr.length()) {
            val p = arr.optJSONObject(i) ?: continue
            val key = p.optString("property_id").ifBlank { p.optString("id") }.trim()
            if (key.isBlank()) continue
            map[key] = p.opt("value")
        }
        return map
    }

    private fun valueText(v: Any?): String = when (v) {
        null, JSONObject.NULL -> ""
        is String -> v
        is JSONArray, is JSONObject -> v.toString()
        else -> v.toString()
    }

    private fun propFlag(v: Any?): Boolean? = when (v) {
        null, JSONObject.NULL -> null
        is Boolean -> v
        is String -> when (v.trim().lowercase()) {
            "true", "yes", "1" -> true
            "false", "no", "0" -> false
            else -> null
        }
        is Number -> v.toInt() != 0
        else -> null
    }

    private fun propInt(v: Any?): Int? = when (v) {
        null, JSONObject.NULL -> null
        is Number -> v.toInt()
        is String -> v.trim().toIntOrNull()
        else -> null
    }

    private val VISION_KEYS = listOf("vision", "image", "multimodal", "scout", "llava", "-vl", "vl-", " pixtral", "pixtral")

    private val VENDORS = mapOf(
        "meta" to "Meta", "qwen" to "Qwen", "google" to "Google", "mistral" to "Mistral", "mistralai" to "Mistral",
        "deepseek-ai" to "DeepSeek", "openai" to "OpenAI", "microsoft" to "Microsoft", "baai" to "BAAI",
        "ibm" to "IBM", "tiiuae" to "TII", "moonshotai" to "Moonshot", "bytedance" to "ByteDance",
        "nvidia" to "NVIDIA", "zai" to "Z.ai", "black-forest-labs" to "Black Forest Labs", "stabilityai" to "Stability AI",
        "aisingapore" to "AI Singapore", "ai21" to "AI21", "leonardo" to "Leonardo", "thebloke" to "TheBloke",
    )

    private val ACRONYMS = mapOf(
        "llama" to "Llama", "vl" to "VL", "llava" to "LLaVA", "qwq" to "QwQ", "qwen" to "Qwen", "glm" to "GLM",
        "ai" to "AI", "fp8" to "fp8", "fp16" to "fp16", "moe" to "MoE", "r1" to "R1", "awq" to "AWQ", "gpt" to "GPT",
        "oss" to "OSS", "deepseek" to "DeepSeek",
    )

    /** `@cf/meta/llama-3.3-70b-instruct-fp8-fast` → `Meta Llama 3.3 70b Instruct fp8 Fast` */
    fun prettyLabel(id: String): String {
        val stripped = id.trim().removePrefix("@cf/")
        val slash = stripped.indexOf('/')
        if (slash < 0) return prettyWords(stripped)
        val vendor = stripped.substring(0, slash)
        val model = stripped.substring(slash + 1)
        val vendorName = VENDORS[vendor.lowercase()]
            ?: vendor.split('-', '_').filter { it.isNotBlank() }.joinToString(" ") { it.replaceFirstChar(Char::uppercaseChar) }
        val words = prettyWords(model).split(' ').filter { it.isNotBlank() }
        // 제공업체 이름이 모델 이름 첫 단어와 같으면 반복하지 않는다 (DeepSeek DeepSeek R1 → DeepSeek R1 · mistral/mistral-7b → Mistral 7b)
        val trimmed = if (vendorName.isNotBlank() && words.isNotEmpty() && words[0].equals(vendorName, ignoreCase = true)) words.drop(1) else words
        val pretty = trimmed.joinToString(" ")
        return when {
            vendorName.isBlank() -> pretty
            pretty.isBlank() -> vendorName
            else -> "$vendorName $pretty"
        }
    }

    private fun prettyWords(model: String): String = model.split('-', '_').filter { it.isNotBlank() }.joinToString(" ") { tok ->
        val lower = tok.lowercase()
        when {
            ACRONYMS.containsKey(lower) -> ACRONYMS.getValue(lower)
            tok.any { it.isDigit() } -> {
                // qwen2.5 → Qwen2.5, llama3 → Llama3, 70b · fp8 · 16e 는 그대로
                val prefix = tok.takeWhile { !it.isDigit() }
                val rest = tok.drop(prefix.length)
                when {
                    prefix.isBlank() || prefix.lowercase() == "v" -> lower // 70b · 16e · v0.3
                    ACRONYMS.containsKey(prefix.lowercase()) -> ACRONYMS.getValue(prefix.lowercase()) + rest
                    else -> prefix.replaceFirstChar { it.uppercaseChar() } + rest
                }
            }
            else -> tok.replaceFirstChar { it.uppercaseChar() }
        }
    }
}
