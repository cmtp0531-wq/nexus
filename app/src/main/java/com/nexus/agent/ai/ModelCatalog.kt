package com.nexus.agent.ai

import com.nexus.agent.NexusApp
import org.json.JSONArray
import org.json.JSONObject

/** 제공업체 목록, 키, 모델 목록(불러온 것 캐시)을 한곳에서 다룬다. */
class ModelCatalog(private val app: NexusApp) {

    private val gemini by lazy { GeminiClient(app.http) }
    private val openai by lazy { OpenAiClient(app.http) }

    fun clientFor(p: Provider): LlmClient = if (p.kind == ApiKind.GEMINI) gemini else openai

    fun allProviders(): List<Provider> =
        Providers.presets.map { resolvePlaceholders(it) } + app.settings.customProviders.map { it.toProvider() }

    /** Cloudflare Workers AI 처럼 주소에 계정 ID 가 들어가는 제공업체의 자리표시자를 사용자 값으로 바꾼다. */
    private fun resolvePlaceholders(p: Provider): Provider {
        if (!p.baseUrl.contains(Providers.CLOUDFLARE_ACCOUNT_PLACEHOLDER)) return p
        val acc = accountId()
        if (acc.isBlank()) return p
        return p.copy(baseUrl = p.baseUrl.replace(Providers.CLOUDFLARE_ACCOUNT_PLACEHOLDER, acc))
    }

    fun provider(id: String): Provider? = allProviders().firstOrNull { it.id == id }

    fun keyFor(providerId: String): String? = app.secure.get("key_$providerId")

    fun setKey(providerId: String, key: String?) = app.secure.put("key_$providerId", key)

    /** Cloudflare 계정 ID (32자리) — key_ 로 시작해 다른 키처럼 기기 간 동기화된다 */
    fun accountId(): String = app.secure.get(CF_ACCOUNT_KEY).orEmpty().trim()

    fun setAccountId(id: String?) = app.secure.put(CF_ACCOUNT_KEY, id)

    fun hasKey(p: Provider): Boolean = !p.needsKey || app.secure.has("key_${p.id}")

    /** 화면에 보여 줄 모델 목록: 불러온 목록이 있으면 그것, 없으면 기본 목록 */
    fun models(providerId: String): List<ModelInfo> {
        val p = provider(providerId) ?: return emptyList()
        val cached = app.settings.cachedCatalog(providerId)?.optJSONArray("models")
        if (cached != null && cached.length() > 0) {
            return (0 until cached.length()).map {
                val o = cached.getJSONObject(it)
                ModelInfo(
                    o.getString("id"), o.optString("label", o.getString("id")), o.optBoolean("vision"),
                    if (o.has("free")) o.optBoolean("free") else null, o.optInt("ctx"), o.optString("note")
                )
            }.distinctBy { it.id }
        }
        return p.defaultModels
    }

    fun catalogFetchedAt(providerId: String): Long = app.settings.cachedCatalog(providerId)?.optLong("at") ?: 0L

    /** 제공업체 API 에서 최신 모델 목록을 받아 저장한다. */
    suspend fun refresh(providerId: String): List<ModelInfo> {
        val p = provider(providerId) ?: throw IllegalArgumentException("알 수 없는 제공업체")
        if (p.baseUrl.contains(Providers.CLOUDFLARE_ACCOUNT_PLACEHOLDER)) {
            throw IllegalArgumentException("Cloudflare 계정 ID를 먼저 입력해야 최신 목록을 불러올 수 있습니다")
        }
        val list = clientFor(p).listModels(p, keyFor(providerId))
        // 기본 모델(별칭 포함)은 목록에 없더라도 앞에 남겨 둔다
        val merged = (p.defaultModels.filter { d -> list.none { it.id == d.id } } + list).distinctBy { it.id }
        val arr = JSONArray()
        merged.forEach {
            val o = JSONObject().put("id", it.id).put("label", it.label).put("vision", it.vision)
                .put("ctx", it.context).put("note", it.note)
            it.free?.let { f -> o.put("free", f) }
            arr.put(o)
        }
        app.settings.saveCatalog(providerId, JSONObject().put("at", System.currentTimeMillis()).put("models", arr))
        return merged
    }

    fun labelFor(item: ChainItem): String {
        val p = provider(item.providerId)
        val m = models(item.providerId).firstOrNull { it.id == item.modelId }
        return "${m?.label ?: item.modelId} · ${p?.name ?: item.providerId}"
    }

    companion object {
        /** Cloudflare 계정 ID 를 저장하는 키 이름 (key_ 로 시작해야 기기 간 동기화에 함께 실린다) */
        const val CF_ACCOUNT_KEY = "key_cloudflare_account"
    }
}
