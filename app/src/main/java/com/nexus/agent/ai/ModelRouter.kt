package com.nexus.agent.ai

import com.nexus.agent.NexusApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** 모델 하나의 현재 상태 (화면 표시와 자동 전환 판단에 쓴다) */
data class ModelStatus(
    val cooldownUntil: Long = 0L,
    val lastError: String = "",
    val lastErrorType: ErrType? = null,
    val lastMs: Long = 0L,
    val ok: Int = 0,
    val fail: Int = 0,
)

data class RouterReply(val text: String, val item: ChainItem, val ms: Long, val skipped: List<String>)

/**
 * 여러 AI 모델을 묶어서 하나처럼 쓰게 해 주는 라우터.
 *
 * - 자동 전환 모드: 체인 순서대로 시도하고, 한도(429)·오류가 나면 그 모델을 잠시 쉬게 한 뒤 바로 다음 모델로 넘어간다.
 * - 단일 모델 모드: 고른 모델 하나만 쓴다.
 * - 서버가 알려 준 대기 시간(Retry-After, retryDelay)을 그대로 지켜서 같은 모델을 헛되이 다시 부르지 않는다.
 */
class ModelRouter(private val app: NexusApp) {

    private val _status = MutableStateFlow<Map<String, ModelStatus>>(emptyMap())
    val status: StateFlow<Map<String, ModelStatus>> = _status

    /** 지금 응답을 기다리는 모델 이름 (화면 표시용) */
    private val _active = MutableStateFlow("")
    val active: StateFlow<String> = _active

    private fun update(key: String, f: (ModelStatus) -> ModelStatus) {
        val m = _status.value.toMutableMap()
        m[key] = f(m[key] ?: ModelStatus())
        _status.value = m
    }

    fun resetCooldowns() {
        _status.value = _status.value.mapValues { it.value.copy(cooldownUntil = 0L) }
    }

    /** 지금 설정에서 실제로 시도할 모델 순서 */
    fun candidates(): List<ChainItem> {
        val s = app.settings
        val chain = s.chain
        val usable = chain.filter { item ->
            val p = app.catalog.provider(item.providerId)
            p != null && app.catalog.hasKey(p)
        }
        if (s.routingMode == "single") {
            val one = usable.firstOrNull { it.key == s.singleModelKey }
                ?: chain.firstOrNull { it.key == s.singleModelKey }
                ?: usable.firstOrNull { it.enabled }
            return listOfNotNull(one)
        }
        return usable.filter { it.enabled }
    }

    private fun cooldownFor(e: LlmException): Long {
        val retry = e.retryAfterSec?.times(1000)
        return when (e.type) {
            ErrType.RATE_LIMIT -> (retry ?: 30_000L).coerceIn(3_000L, 10 * 60_000L)
            ErrType.DAILY_LIMIT -> (retry ?: 60 * 60_000L).coerceAtLeast(10 * 60_000L)
            ErrType.AUTH -> 10 * 60_000L
            ErrType.NOT_FOUND -> 30 * 60_000L
            ErrType.NO_KEY -> 60_000L
            ErrType.BAD_REQUEST -> 60_000L
            ErrType.SERVER -> (retry ?: 15_000L).coerceIn(3_000L, 5 * 60_000L)
            ErrType.NETWORK -> 5_000L
            ErrType.EMPTY -> 5_000L
            ErrType.BLOCKED -> 3_000L
        }
    }

    /**
     * 요청을 보낸다. [build] 는 모델마다 요청을 만든다 (비전 모델에만 화면 이미지를 붙이기 위해).
     * [onSwitch] 는 다른 모델로 넘어갈 때 이유를 알려 준다.
     */
    suspend fun complete(
        requireVision: Boolean = false,
        onSwitch: (String) -> Unit = {},
        build: suspend (ChainItem) -> LlmRequest,
    ): RouterReply {
        var cands = candidates()
        if (requireVision) cands = cands.filter { it.vision }
        if (cands.isEmpty()) {
            throw LlmException(
                ErrType.NO_KEY,
                if (requireVision) "이미지를 볼 수 있는 모델이 체인에 없습니다. AI 모델 화면에서 비전 모델을 켜 주세요."
                else "사용할 수 있는 모델이 없습니다. AI 모델 화면에서 API 키를 넣고 모델을 켜 주세요."
            )
        }
        val skipped = mutableListOf<String>()
        val started = System.currentTimeMillis()
        var rounds = 0
        while (true) {
            rounds++
            for (item in cands) {
                val now = System.currentTimeMillis()
                val st = _status.value[item.key]
                if (st != null && st.cooldownUntil > now) {
                    val sec = (st.cooldownUntil - now) / 1000
                    skipped += "${item.modelId}: 쉬는 중 ${sec}초 (${st.lastError.take(60)})"
                    continue
                }
                val p = app.catalog.provider(item.providerId) ?: continue
                val label = app.catalog.labelFor(item)
                _active.value = label
                val t0 = System.currentTimeMillis()
                try {
                    val req = build(item)
                    val text = app.catalog.clientFor(p).complete(p, app.catalog.keyFor(p.id), item.modelId, req)
                    val ms = System.currentTimeMillis() - t0
                    update(item.key) { it.copy(lastMs = ms, ok = it.ok + 1, cooldownUntil = 0L, lastError = "", lastErrorType = null) }
                    app.settings.addUsage(item.key)
                    _active.value = ""
                    return RouterReply(text, item, ms, skipped)
                } catch (e: CancellationException) {
                    _active.value = ""
                    throw e
                } catch (e: LlmException) {
                    val cd = cooldownFor(e)
                    update(item.key) {
                        it.copy(cooldownUntil = System.currentTimeMillis() + cd, lastError = e.message.orEmpty(), lastErrorType = e.type, fail = it.fail + 1)
                    }
                    val why = "${item.modelId}: ${e.message.orEmpty().take(120)}"
                    skipped += why
                    if (cands.size > 1) onSwitch(why)
                } catch (e: Exception) {
                    update(item.key) {
                        it.copy(cooldownUntil = System.currentTimeMillis() + 5_000L, lastError = e.message.orEmpty(), lastErrorType = ErrType.SERVER, fail = it.fail + 1)
                    }
                    val why = "${item.modelId}: ${e.javaClass.simpleName} ${e.message.orEmpty().take(100)}"
                    skipped += why
                    if (cands.size > 1) onSwitch(why)
                }
            }
            _active.value = ""
            // 모두 실패했거나 쉬는 중이면, 가장 빨리 풀리는 모델을 잠깐 기다렸다가 한 번 더 돈다.
            val now = System.currentTimeMillis()
            val soonest = cands.minOf { _status.value[it.key]?.cooldownUntil ?: 0L }
            val wait = soonest - now
            if (rounds < 4 && wait in 0..25_000 && now - started + wait < 60_000) {
                onSwitch("모든 모델이 잠시 한도에 걸려 ${(wait / 1000) + 1}초 기다립니다")
                delay(wait.coerceAtLeast(500))
                continue
            }
            val summary = skipped.distinct().takeLast(8).joinToString("\n• ", prefix = "• ")
            throw LlmException(ErrType.RATE_LIMIT, "사용 가능한 모델이 모두 실패했습니다.\n$summary")
        }
    }

    /** 연결 테스트: 짧은 요청을 보내 응답 시간과 결과를 돌려준다. */
    suspend fun test(item: ChainItem): String {
        val p = app.catalog.provider(item.providerId) ?: return "제공업체를 찾을 수 없음"
        val t0 = System.currentTimeMillis()
        return try {
            val text = app.catalog.clientFor(p).complete(
                p, app.catalog.keyFor(p.id), item.modelId,
                LlmRequest(
                    system = "You are a connection test. Reply with JSON only.",
                    user = "Return exactly this JSON: {\"ok\": true, \"lang\": \"ko\", \"msg\": \"안녕하세요\"}",
                    maxTokens = 512,
                )
            )
            val ms = System.currentTimeMillis() - t0
            update(item.key) { it.copy(lastMs = ms, ok = it.ok + 1, cooldownUntil = 0L, lastError = "", lastErrorType = null) }
            "성공 · ${ms}ms · ${text.take(80)}"
        } catch (e: LlmException) {
            update(item.key) { it.copy(lastError = e.message.orEmpty(), lastErrorType = e.type, fail = it.fail + 1) }
            "실패 · ${e.message}"
        } catch (e: Exception) {
            "실패 · ${e.javaClass.simpleName}: ${e.message}"
        }
    }
}
