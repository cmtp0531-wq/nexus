package com.nexus.agent.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.nexus.agent.NexusApp
import com.nexus.agent.agent.DiagnosticLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/** 모델 하나의 현재 상태 (화면 표시와 자동 전환 판단에 쓴다) */
data class ModelStatus(
    val cooldownUntil: Long = 0L,
    val lastError: String = "",
    val lastErrorType: ErrType? = null,
    val lastMs: Long = 0L,
    val ok: Int = 0,
    val fail: Int = 0,
    /** 1.0.123 — 한도(429/quota)로 쿨다운 중인지 (rateLimit 기록) */
    val rateLimit: Boolean = false,
)

data class RouterReply(
    val text: String, val item: ChainItem, val ms: Long, val skipped: List<String>,
    /** 1.0.52 — 출력 한도·연결 끊김으로 답이 도중에 잘렸는지 (이어쓰기 판단용) */
    val truncated: Boolean = false,
    /** 1.0.123 — 이번 호출에서 한도(429/quota)로 실패해 건너뛴 모델 이름들 (자동 폴백 로그용) */
    val rateLimited: List<String> = emptyList(),
)

/**
 * 1.0.43 — 간단한 일상 대화 초고속 패스트트랙 라우팅 상수 (순수
 * 로직이라 단위 테스트로 검증한다).
 * FAST 분야는 2.5초 안에 답이 없으면 백업 모델과 즉시 병렬 경주해 1~2초 안에 즉답한다.
 */
object FastChatRoute {
    const val HEDGE_MS = 2_500L
    const val MAX_TOKENS = 600
    /** 1.0.44 — 일반·학습·글쓰기·검색 등 모든 AI 호출의 기본 헤지(병렬 경주) 시점: 6초 */
    const val DEFAULT_HEDGE_MS = 6_000L
    /** 1.0.48 — 스트리밍 첫 토큰(첫 글자)이 안 나오면 다음 모델을 병렬로 붙이는 시간: 기본 3초 */
    const val STREAM_FIRST_TOKEN_HEDGE_MS = 3_000L
    /**
     * 1.0.49 — 첫 토큰이 나온 뒤 스트리밍 전체를 허용하는 최대 시간(3분).
     * 첫 토큰 전에는 attemptTimeoutMs 를 적용하고, 첫 토큰 후에는 이 전체 시간까지 넉넉히 받는다.
     * (긴 답변을 쓰는 도중 짧은 attemptTimeoutMs 로 잘려 반쪽 답이 나오던 버그 수정)
     */
    const val STREAM_TOTAL_TIMEOUT_MS = 180_000L

    /** 1.0.52 — 일반 대화는 첫 글자가 1.5초 안에 안 나오면 바로 다음 모델도 함께 부른다 (5초 안에 답이 나오게) */
    const val FAST_FIRST_TOKEN_HEDGE_MS = 1_500L

    /**
     * 요청된 hedge 가 없을 때 분야별 기본 hedge.
     * 1.0.44 — FAST 2.5초, 나머지는 모두 6초에 백업 모델이 같이 뛰어 1분 대기를 막는다.
     * 음수(-1)는 헤지 없음(오프라인 로컬 단독 등).
     */
    fun hedgeFor(domain: TaskDomain, requestedMs: Long): Long = when {
        requestedMs < 0L -> 0L
        requestedMs > 0L -> requestedMs
        domain == TaskDomain.FAST -> HEDGE_MS
        else -> DEFAULT_HEDGE_MS
    }

    /** 스트리밍 첫 토큰 헤지 시간: FAST 1.5초(1.0.52) · 그 외 3초 */
    fun streamFirstTokenHedgeFor(domain: TaskDomain): Long =
        if (domain == TaskDomain.FAST) FAST_FIRST_TOKEN_HEDGE_MS else STREAM_FIRST_TOKEN_HEDGE_MS
}

/** 1.0.24 — 깊게 생각하기 병렬 호출 한 건의 결과 (실패는 예외 대신 이유 문자열) */
data class ParallelResult(val text: String? = null, val error: String = "")

/**
 * 여러 AI 모델을 묶어서 하나처럼 쓰게 해 주는 라우터.
 *
 * - 자동 전환 모드: 체인 순서대로 시도하고, 한도(429)·오류가 나면 그 모델을 잠시 쉬게 한 뒤 바로 다음 모델로 넘어간다.
 * - 단일 모델 모드: 고른 모델 하나만 쓴다.
 * - 서버가 알려 준 대기 시간(Retry-After, retryDelay)을 그대로 지켜서 같은 모델을 헛되이 다시 부르지 않는다.
 */
class ModelRouter(private val app: NexusApp) {

    /**
     * 1.0.123 — 초고속 O(1) 모델 상태 머신 (AVAILABLE / COOLDOWN / DISABLED).
     *  - 한도 걸린 모델은 0ms 즉시 쿨다운 마킹 후 다음 순위 모델로 자동 폴백
     *  - 404·인증·키 없음은 영구 제외(DISABLED) — 설정이 바뀔 때까지 재검토·호출 없음
     *  - 실측 avgLatencyMs ≤ 1000ms 빠른 모델 최우선, > 2500ms 느린 모델 강등
     */
    val health = ModelHealthRegistry()

    /** `모델 건강: 가능 A / 대기 C / 제외 D` (DiagnosticLog 요약용) */
    fun healthSummary(now: Long = System.currentTimeMillis()): String = health.summary(now)

    /** 한도(429/quota)로 지금 쿨다운 중인 모델 key 들 — 호출 전 excludeModels 로 넘긴다 */
    fun rateLimitedKeys(now: Long = System.currentTimeMillis()): Set<String> = health.rateLimitedKeys(now)

    private val _status = MutableStateFlow<Map<String, ModelStatus>>(emptyMap())
    val status: StateFlow<Map<String, ModelStatus>> = _status

    /** 지금 응답을 기다리는 모델 이름 (화면 표시용) */
    private val _active = MutableStateFlow("")
    val active: StateFlow<String> = _active

    /**
     * 1.0.41 — 실시간 인터넷 연결 여부. 기본은 ConnectivityManager 로 확인하고,
     * 단위 테스트에서는 이 람다를 직접 바꿔 끼워 오프라인 상황을 재현한다.
     */
    @Volatile var isOnline: () -> Boolean = { detectOnline() }

    private val _online = MutableStateFlow(true)
    /** 1.0.52 — 연결 상태 변화 (끊겼다가 붙으면 [다시 보내기] 를 띄운다) */
    val online: StateFlow<Boolean> = _online

    fun watchNetwork() {
        refreshOnline()
        runCatching {
            app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { forgiveNetworkErrors(); _online.value = true }
                override fun onLost(network: android.net.Network) { _online.value = false }
            })
        }
    }

    /** 인터넷이 끊겨서 실패한 모델은 잘못이 없으므로 쉬게 두지 않는다 */
    fun forgiveNetworkErrors() {
        health.forgive(ErrType.NETWORK)
        _status.value = _status.value.mapValues { (_, s) -> if (s.lastErrorType == ErrType.NETWORK) s.copy(cooldownUntil = 0L) else s }
    }

    /** 1.0.41 — 지금 오프라인인지 (웹 검색·외부 API 대신 로컬 채팅으로 직행하는 판단) */
    fun isOffline(): Boolean = !runCatching { isOnline() }.getOrDefault(true)

    /**
     * 1.0.107 — 매 턴 라우팅 직전 단일 네트워크 판정: 실제 연결을 지금 한 번 확인하고 UI 가 보는 [_online] 도
     * 같은 값으로 맞춘다. 인터넷 복귀 직후 stale 캐시 때문에 라우팅은 오프라인·화면은 온라인(또는 반대)으로
     * 갈라지던 불일치를 없앤다.
     * @return true = 온라인
     */
    fun refreshOnline(): Boolean {
        val on = !isOffline()
        if (_online.value != on) _online.value = on
        return on
    }

    private fun detectOnline(): Boolean = runCatching {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val n = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(n) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(true)

    /** 1.0.41 — 지금 실행 가능한 온디바이스 로컬 모델 항목 (모델 파일이 준비됐을 때만). 체인에 없어도 라우팅에 넣는다 */
    fun localOnDeviceItem(): ChainItem? {
        val file = runCatching {
            app.localModels.resolveReadyFile(app.settings.localModelPath, app.settings.localModelName)
        }.getOrNull() ?: return null
        return ChainItem(Providers.LOCAL_ONDEVICE_ID, file.name, vision = false)
    }

    /** 1.0.41 — 오프라인에서도 응답할 수 있는 모델이 있는지 (1.0.45 — 로컬 전용 후보로 정확히 판정) */
    fun hasOfflineModel(): Boolean = candidates(TaskDomain.GENERAL, localOnly = true).isNotEmpty()

    private fun update(key: String, f: (ModelStatus) -> ModelStatus) {
        val m = _status.value.toMutableMap()
        m[key] = f(m[key] ?: ModelStatus())
        _status.value = m
    }

    fun resetCooldowns() {
        health.resetCooldowns()
        health.onConfigChanged()
        _status.value = _status.value.mapValues { it.value.copy(cooldownUntil = 0L, rateLimit = false) }
        app.settings.deadModels = emptyMap()
        slowUntil.clear()
        lastConfigSig = -1
    }

    // ─────────── 1.0.52 — 없어진(404) 모델 기억 · 화면에 보여 줄 짧은 이유 ───────────

    /** 404 를 받은 모델은 하루 동안 아예 부르지 않는다. 앱을 다시 켜도 기억해 같은 경고·지연이 되풀이되지 않는다 */
    private fun isDead(key: String, now: Long = System.currentTimeMillis()): Boolean = (app.settings.deadModels[key] ?: 0L) > now

    private fun markDead(key: String) {
        val now = System.currentTimeMillis()
        app.settings.deadModels = app.settings.deadModels.filterValues { it > now } + (key to now + DEAD_MS)
    }

    private fun clearDead(key: String) {
        val m = app.settings.deadModels
        if (key in m) app.settings.deadModels = m - key
    }

    /** 최근 첫 글자가 늦었던 모델 (일반 대화 순서에서 잠시 뒤로 미룬다) */
    private val slowUntil = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 1.0.123 — 모델 목록(설정 체인) 서명 — 바뀌면 DISABLED 모델을 다시 검토한다 */
    @Volatile private var lastConfigSig: Int = -1

    /** 1.0.54 — 모델별 실측 지연 지수이동평균(EWMA). 화면 조작(DEVICE) 라우팅에서 빠른 모델을 고르는 데 쓴다 */
    private val ewmaMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun noteLatency(key: String, ms: Long) {
        if (ms <= 0L) return
        ewmaMs.merge(key, ms) { old, fresh -> (old * 3 + fresh) / 4 }
    }

    private fun noteFirstToken(item: ChainItem, ms: Long) {
        if (ms > SLOW_FIRST_TOKEN_MS) slowUntil[item.key] = System.currentTimeMillis() + SLOW_MEMORY_MS else slowUntil.remove(item.key)
    }

    private fun reasonOf(e: Throwable?): String = when (e) {
        is LlmException -> friendlyReason(e.type)
        else -> "연결 오류"
    }

    companion object {
        private const val DEAD_MS = 24 * 60 * 60_000L
        private const val SLOW_FIRST_TOKEN_MS = 2_500L
        private const val SLOW_MEMORY_MS = 10 * 60_000L
        /** 1.0.123 — 타임아웃 가드: 단순 화면 조작(목표 1000ms 모드)에서 응답 없는 모델 하나에 6~15초 묶이지 않게 하는 상한 */
        const val FAST_GUARD_TIMEOUT_MS = 4_500L
        /** 1.0.123 — 모든 후보가 COOLDOWN 일 때만 가장 빨리 풀리는 untilMs 까지 짧게 대기 (최대 이 값) */
        const val ALL_COOLDOWN_MAX_WAIT_MS = 15_000L
        const val ALL_COOLDOWN_TOTAL_BUDGET_MS = 20_000L

        /** 상태 줄·요약에 쓰는 짧은 한국어 이유 (서버 원문·404 문구를 그대로 보여 주지 않는다) */
        const val NET_LOST_MESSAGE = "인터넷 연결이 불안정해 답을 받지 못했어요."

        fun friendlyReason(type: ErrType): String = when (type) {
            ErrType.RATE_LIMIT -> "잠시 요청이 몰림"
            ErrType.DAILY_LIMIT -> "오늘 한도 또는 크레딧 소진"
            ErrType.AUTH -> "API 키 확인 필요"
            ErrType.NOT_FOUND -> "지금은 제공되지 않는 모델"
            ErrType.NO_KEY -> "API 키 없음"
            ErrType.BAD_REQUEST -> "이 요청을 받지 못하는 모델"
            ErrType.SERVER -> "AI 서버 오류"
            ErrType.NETWORK -> "응답이 늦거나 연결 끊김"
            ErrType.EMPTY -> "빈 응답"
            ErrType.BLOCKED -> "안전 필터에 막힘"
        }
    }

    /** 지금 설정에서 실제로 시도할 모델 순서. [coding] 이면 Claude 우선 → 무료 코딩 특화 → 일반 체인 순. */
    fun candidates(coding: Boolean = false): List<ChainItem> = candidates(TaskDomain.GENERAL, coding)

    /**
     * 1.0.36 — 분야별 AI 강점 프로필 기반 스마트 모델 자동 배정.
     * [Settings.smartRouting] 이 켜져 있으면 등록된 모델 목록을 [domain] 에 맞춰 강점 순으로 동적 정렬한다.
     *  - CODING: codingCandidates(코딩 특화·폴백 보충) → 강점 순
     *  - WRITING / LEARNING / FAST / CRITIC: 등록된 모델을 분야 점수순으로 정렬
     */
    /** 1.0.47 — 초고속 의도 분류 결과(IntentKind)에 맞춰 후보를 재정렬한다 (SMALL_TALK=가장 빠른 모델 · WORK=Gemini · CODING=Claude/GPT · WRITING=GPT/Claude) */
    fun candidates(domain: TaskDomain, coding: Boolean = false, localOnly: Boolean = false, intent: IntentKind? = null): List<ChainItem> =
        candidatesWithLatency(domain, coding, localOnly, intent, null)

    /**
     * 1.0.123 — [latencyTargetMs] 가 주어지면(ModelHealthRegistry 실측 목표) 사용 가능한 모델 중
     * 실측 ≤ target 인 빠른 모델을 최우선, >2500ms 느린 모델을 뒤로 강등한 목록을 돌려준다.
     */
    fun candidatesWithLatency(
        domain: TaskDomain,
        coding: Boolean = false,
        localOnly: Boolean = false,
        intent: IntentKind? = null,
        latencyTargetMs: Long? = null,
    ): List<ChainItem> {
        val s = app.settings
        val effDomain = if (coding) TaskDomain.CODING else domain
        val chain = s.chain
        // 1.0.123 — API 키·모델 목록(체인)이 바뀌면 DISABLED(영구 제외) 모델을 다시 검토한다
        val cfgSig = chain.hashCode() * 31 + s.customProviders.hashCode()
        if (cfgSig != lastConfigSig) {
            lastConfigSig = cfgSig
            health.onConfigChanged()
        }
        val usable = chain.filter { item ->
            val p = app.catalog.provider(item.providerId)
            p != null && app.catalog.hasKey(p)
        }
        val online = runCatching { isOnline() }.getOrDefault(true) && !localOnly
        val localItem = localOnDeviceItem()
        val baseUrlOf: (String) -> String? = { id -> runCatching { app.catalog.provider(id)?.baseUrl }.getOrNull() }
        val spread: (List<ChainItem>) -> List<ChainItem> = { list ->
            if (s.smartRouting) ModelRoutePlanner.spread(list, effDomain) { item -> s.usageToday(item.key) } else list
        }
        if (s.routingMode == "single") {
            val one = usable.firstOrNull { it.key == s.singleModelKey }
                ?: chain.firstOrNull { it.key == s.singleModelKey }
                ?: usable.firstOrNull { it.enabled }
            val list = listOfNotNull(one)
            // 1.0.41 — 오프라인인데 고른 모델이 인터넷 전용이면 로컬 모델로 대체한다 (1.0.45 — localOnly 강제)
            val single = if (!online) ModelRoutePlanner.forNetwork(spread(list), online = false, localItem = localItem, baseUrlOf = baseUrlOf) else spread(list)
            single.forEach { health.ensure(it.key, ModelHealthRegistry.roleFor(it.providerId, it.modelId), 0) }
            return single
        }
        val enabled = usable.filter { it.enabled }
        val base = if (effDomain == TaskDomain.CODING) codingCandidates(enabled) else enabled
        val ordered = spread(base)
        // 1.0.47 — 초고속 의도 분류에 맞는 전문 AI 를 맨 앞으로 (온라인일 때만 재정렬)
        val byIntent = if (online && intent != null && intent != IntentKind.UNKNOWN) FastIntentRouter.order(ordered, intent) else ordered
        // 1.0.54 — 화면 조작(DEVICE)은 정적 속도 등급만으로 부족하다: 실측 지연(ewmaMs)과 최근 느렸던 모델(slowUntil)까지 반영
        // 1.0.86 — 코딩·화면 조작에서는 allam-2-7b 같은 저성능 소형 모델(1~9B)을 아예 후보에서 빼고 최상위 가용 모델을 직결한다
        val nowMs = System.currentTimeMillis()
        val premiumPath = online && (intent == IntentKind.DEVICE || intent == IntentKind.CODING || effDomain == TaskDomain.CODING)
        // 1.0.120 — PLAN(상위 생각: 계획·복구·최종 판단)도 최상위 온라인 모델 우선 경로로 보낸다
        val premiumOrPlan = premiumPath || (online && intent == IntentKind.PLAN)
        val noWeak = if (premiumPath) FastIntentRouter.dropWeakSmall(byIntent) else byIntent
        val tuned = when {
            online && intent == IntentKind.DEVICE -> FastIntentRouter.orderDevice(noWeak, ewmaMs, slowUntil, nowMs)
            // 1.0.98 — 코딩 경로는 Claude → GPT 상위 → Gemini Pro → DeepSeek/Qwen Coder/Codestral/Devstral → 기타 순으로 고정하고 일반 gemma 는 후보에서 뺀다
            premiumPath && (effDomain == TaskDomain.CODING || intent == IntentKind.CODING) -> FastIntentRouter.orderCoding(noWeak)
            premiumOrPlan -> FastIntentRouter.orderPremium(noWeak)
            else -> noWeak
        }
        // 1.0.123 — 화면 조작 속도↔정확도 슬라이더: 0.6 이상(정확도 우선)이면 DEVICE 후보도 상위 정확 모델 비중을 늘린다
        val balanceTuned = if (online && intent == IntentKind.DEVICE && com.nexus.agent.agent.UiControlPolicy.preferSmartModel(s.uiControlBalance)) {
            FastIntentRouter.orderDeviceByBalance(tuned, s.uiControlBalance, ewmaMs, slowUntil, nowMs)
        } else tuned
        // 1.0.52 — 방금 첫 글자가 늦었던 모델은 일반 대화에서 잠시 뒤로 미룬다
        val quickFirst = if (effDomain == TaskDomain.FAST) balanceTuned.sortedBy { if ((slowUntil[it.key] ?: 0L) > nowMs) 1 else 0 } else balanceTuned
        // 1.0.41 — 오프라인: 온라인 API(Gemini 등)를 불러 타임아웃 나지 않도록 온디바이스·LAN 로컬 서버만 남긴다
        // 1.0.119 [P0-2] — online 이면 명시적 로컬 전용(localOnly)이 아닌 이상 온디바이스 로컬 모델을 회전·백업·헤지에서 제외한다
        val netOrdered = ModelRoutePlanner.forNetwork(quickFirst, online, localItem, baseUrlOf, explicitLocalOnly = localOnly)
        // 1.0.123 — ModelHealthRegistry: 지금 바로 가능한(AVAILABLE) 모델 중 실측 ≤1000ms 빠른 모델 최우선, >2500ms 느린 모델은 뒤로 강등
        val orderedByHealth = if (latencyTargetMs != null) health.orderForTarget(netOrdered, { it.key }, nowMs, latencyTargetMs) else netOrdered
        // 1.0.123 — 후보를 해시맵 O(1) 상태 머신에 등록 (우선순위 = 후보 순서)
        orderedByHealth.forEachIndexed { idx, it -> health.ensure(it.key, ModelHealthRegistry.roleFor(it.providerId, it.modelId), idx) }
        return orderedByHealth
    }

    /**
     * 1.0.22 — 코딩 요청 라우팅.
     *  - 체인의 사용 가능한 모델 중 Claude 가 있으면 최우선
     *  - 없거나 Claude 가 실패하면 무료 코딩 특화 모델(OpenRouter :free 코더, Qwen Coder, Devstral, StarCoder 등)
     *  - 키가 등록된 제공업체의 카탈로그에 무료 코딩 모델이 있으면 체인에 없어도 폴백 후보로 채운다 (체인 항목 다음)
     *  - 나머지 일반 체인
     */
    private val CODING_SPECIALISTS = listOf(
        "anthropic" to listOf("claude-opus-5-6", "claude-sonnet-5-6", "claude-opus-5-5", "claude-sonnet-5-5"),
        "openai" to listOf("gpt-5.5", "gpt-5.4", "gpt-5.2", "gpt-5.1", "gpt-5"),
    )

    private fun codingCandidates(enabled: List<ChainItem>): List<ChainItem> {
        fun freeOf(item: ChainItem): Boolean {
            if (item.modelId.endsWith(":free") || item.modelId == "openrouter/free") return true
            val info = app.catalog.models(item.providerId).firstOrNull { it.id == item.modelId }
            return info?.free == true
        }
        val inChain = enabled.map { RouteCandidate(it, freeOf(it)) }
        val keys = inChain.map { it.item.key }.toSet()
        val extras = mutableListOf<RouteCandidate>()
        // 1.0.52 — Claude·OpenAI 키를 등록해 뒀는데 모델 목록에는 넣지 않았으면, 코딩할 때만 대표 모델을 하나씩 보충한다
        for ((pid, prefer) in CODING_SPECIALISTS) {
            if (inChain.any { it.item.providerId == pid } || app.settings.chain.any { it.providerId == pid }) continue
            val p = app.catalog.provider(pid) ?: continue
            if (!app.catalog.hasKey(p)) continue
            val list = app.catalog.models(pid)
            val pick = prefer.firstNotNullOfOrNull { id -> list.firstOrNull { it.id == id } } ?: continue
            extras += RouteCandidate(ChainItem(pid, pick.id, vision = pick.vision), free = false)
        }
        // 체인에 무료 코딩 모델이 없을 때만 카탈로그에서 키가 있는 무료 코딩 모델을 보충한다
        if (inChain.none { CodingRouting.isFreeCoding(it) }) {
            val providers = app.catalog.allProviders()
            for (p in providers) {
                if (!app.catalog.hasKey(p)) continue
                val add = app.catalog.models(p.id)
                    .filter { it.free == true && CodingRouting.isCodingModel(it.id) }
                    .take(2)
                    .map { RouteCandidate(ChainItem(p.id, it.id, vision = it.vision), free = true) }
                    .filter { it.item.key !in keys }
                extras += add
            }
        }
        return CodingRouting.order(inChain + extras).map { it.item }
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

    private sealed interface Attempt {
        class Ok(val text: String, val item: ChainItem, val ms: Long, val truncated: Boolean) : Attempt
        class Fail(val item: ChainItem, val type: ErrType, val why: String) : Attempt
    }

    private fun isCooling(item: ChainItem, now: Long = System.currentTimeMillis()): Boolean =
        // 1.0.123 — ModelHealthRegistry O(1) 조회: COOLDOWN/DISABLED 는 네트워크 호출 없이 즉시 건너뛴다 (만료된 COOLDOWN 은 자동 복귀)
        !health.isAvailable(item.key, now) ||
            (_status.value[item.key]?.cooldownUntil ?: 0L) > now || isDead(item.key, now)

    private fun markFail(item: ChainItem, type: ErrType, msg: String, cd: Long, retryAfterSec: Long? = null) {
        if (type == ErrType.NOT_FOUND) markDead(item.key)
        val now = System.currentTimeMillis()
        // 1.0.123 — 429/한도는 0ms 즉시 쿨다운 마킹, 404·인증·키 없음은 영구 제외(DISABLED) — 다음 순위 모델로 즉시 폴백
        val rec = health.onFailure(item.key, type, cooldownMs = cd, retryAfterSec = retryAfterSec, now = now)
        // 1.0.126 — 오류·느린 모델 자동 스위치 OFF (401·403·404 1회 즉시 · 일반 오류 연속 3회 · 429/한도는 쿨다운만)
        if (!ModelAutoOffPolicy.isTemporaryLimit(type)) {
            val prev = autoErrStreak[item.key] ?: 0
            val decision = ModelAutoOffPolicy.onFailure(prev, type)
            if (decision.off) tryAutoOff(item, decision.reason) else autoErrStreak[item.key] = decision.errorStreak
        }
        val until = if (rec.state == ModelHealthState.COOLDOWN) rec.untilMs else now + cd
        update(item.key) {
            it.copy(
                cooldownUntil = until, lastError = msg, lastErrorType = type, fail = it.fail + 1,
                rateLimit = type == ErrType.RATE_LIMIT || type == ErrType.DAILY_LIMIT,
            )
        }
    }

    // ─────────── 1.0.126 — 오류·느린 모델 자동 스위치 OFF ───────────

    /** 모델 key 별 연속 오류 횟수 (성공하면 0 으로 초기화) */
    private val autoErrStreak = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** 모델 key 별 연속 느린 응답(>=6초) 횟수 */
    private val autoSlowStreak = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * 1.0.126 — 모델 스위치를 실제로 끈다: Settings.chain 의 enabled=false 영구 저장 + 사유 저장 + 진단 로그.
     *  · 안전장치: 켜져 있는 마지막 1개 모델은 절대 끄지 않는다 (전부 꺼져 먹통 사고 방지).
     *  반환: 실제로 꼈으면 true.
     */
    private fun tryAutoOff(item: ChainItem, reason: String): Boolean {
        val s = app.settings
        val chain = s.chain
        val idx = chain.indexOfFirst { it.key == item.key && it.enabled }
        if (idx < 0) return false
        val chip = ModelAutoOffPolicy.chipLabel(reason)
        if (chain.count { it.enabled } <= 1) {
            // 마지막 한 개 모델은 켜 둔다 — 사유만 저장하고 카운트를 리셋해 다음 기회에 다시 판단한다
            if (chip.isNotBlank()) runCatching { s.autoOffReasons = s.autoOffReasons + (item.key to chip) }
            autoErrStreak.remove(item.key)
            autoSlowStreak.remove(item.key)
            return false
        }
        val updated = chain.toMutableList().also { it[idx] = it[idx].copy(enabled = false) }
        s.chain = updated
        s.autoOffReasons = s.autoOffReasons + (item.key to chip)
        autoErrStreak.remove(item.key)
        autoSlowStreak.remove(item.key)
        val name = runCatching { app.catalog.labelFor(item) }.getOrDefault(item.key)
        runCatching {
            DiagnosticLog.record(
                kind = DiagnosticLog.Kind.WARN,
                tool = "모델 자동 비활성화",
                ok = true,
                detail = "자동 비활성화: $name ($chip)",
                model = item.modelId,
            )
        }
        return true
    }

    /** 1.0.126 — 사용자가 모델 스위치를 다시 켰을 때: 사유·연속 실패 카운트·모델 상태를 초기화한다 */
    fun onModelEnabledByUser(key: String) {
        autoErrStreak.remove(key)
        autoSlowStreak.remove(key)
        val s = app.settings
        if (key in s.autoOffReasons) s.autoOffReasons = s.autoOffReasons - key
        health.resetModel(key)
    }

    /** 모델 하나에 한 번 요청한다. 취소 말고는 예외를 밖으로 던지지 않는다. */
    private suspend fun attempt(item: ChainItem, timeoutMs: Long, build: suspend (ChainItem) -> LlmRequest): Attempt {
        val p = app.catalog.provider(item.providerId) ?: run {
            // 1.0.123 — 제공업체/키 없음은 영구 제외
            health.onFailure(item.key, ErrType.NO_KEY)
            return Attempt.Fail(item, ErrType.NO_KEY, "제공업체 없음")
        }
        _active.value = app.catalog.labelFor(item)
        val t0 = System.currentTimeMillis()
        // 1.0.40 — 온디바이스 로컬 AI 는 첫 모델 로드·생성이 느려서 타임아웃을 넉넉히 준다
        val effTimeoutMs = if (item.providerId == Providers.LOCAL_ONDEVICE_ID) LocalLlmClient.localTimeout(timeoutMs) else timeoutMs
        return try {
            var finish = ""
            val req = build(item).let { r -> r.copy(onFinish = { f -> finish = f; r.onFinish?.invoke(f) }) }
            val text = withTimeout(effTimeoutMs) {
                val client = app.catalog.clientFor(p)
                if (req.viaStream) client.stream(p, app.catalog.keyFor(p.id), item.modelId, req) {}
                else client.complete(p, app.catalog.keyFor(p.id), item.modelId, req)
            }
            if (text.isBlank()) throw LlmException(ErrType.EMPTY, "응답이 비어 있음")
            val ms = System.currentTimeMillis() - t0
            noteLatency(item.key, ms)
            health.onSuccess(item.key, ms)
            // 1.0.126 — 성공: 오류 연속 카운트 초기화 + 과도한 지연(>=6초) 연속 2회면 자동 OFF
            autoErrStreak.remove(item.key)
            val slowDecision = ModelAutoOffPolicy.onSuccess(autoSlowStreak[item.key] ?: 0, ms)
            if (slowDecision.off) tryAutoOff(item, slowDecision.reason)
            else if (slowDecision.slowStreak > 0) autoSlowStreak[item.key] = slowDecision.slowStreak
            else autoSlowStreak.remove(item.key)
            update(item.key) { it.copy(lastMs = ms, ok = it.ok + 1, cooldownUntil = 0L, lastError = "", lastErrorType = null, rateLimit = false) }
            app.settings.addUsage(item.key)
            Attempt.Ok(text, item, ms, isTruncatedFinish(finish))
        } catch (e: TimeoutCancellationException) {
            // 바깥 작업 자체가 끝난 경우라면 그대로 취소를 전달한다
            currentCoroutineContext().ensureActive()
            val msg = "응답이 ${effTimeoutMs / 1000}초 넘게 없음"
            markFail(item, ErrType.NETWORK, msg, 20_000L)
            Attempt.Fail(item, ErrType.NETWORK, msg)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            // 1.0.123 — 429/한도는 백오프 대기 없이 즉시 쿨다운 마킹하고 바로 다음 모델로 넘어간다
            markFail(item, e.type, e.message.orEmpty(), cooldownFor(e), e.retryAfterSec)
            Attempt.Fail(item, e.type, friendlyReason(e.type))
        } catch (e: Exception) {
            markFail(item, ErrType.SERVER, e.message.orEmpty(), 5_000L)
            Attempt.Fail(item, ErrType.SERVER, "연결 오류")
        }
    }

    /**
     * 먼저 [primary] 에 보내고, [hedgeMs] 안에 답이 없으면 [backup] 에도 같이 보내서 먼저 온 답을 쓴다.
     * (응답이 가끔 크게 늦어지는 무료 서버의 '꼬리 지연'을 줄이는 방법)
     */
    private suspend fun race(
        primary: ChainItem, backup: ChainItem, hedgeMs: Long, timeoutMs: Long,
        onSwitch: (String) -> Unit, build: suspend (ChainItem) -> LlmRequest,
    ): List<Attempt> = coroutineScope {
        val a = async { attempt(primary, timeoutMs, build) }
        val early = withTimeoutOrNull(hedgeMs) { a.await() }
        if (early != null) return@coroutineScope listOf(early)
        onSwitch("${ModelSkills.shortName(primary.modelId)} 응답이 늦어 ${ModelSkills.shortName(backup.modelId)} 에도 함께 물어봅니다")
        val b = async { attempt(backup, timeoutMs, build) }
        val (idx, first) = select<Pair<Int, Attempt>> {
            a.onAwait { 0 to it }
            b.onAwait { 1 to it }
        }
        val result = if (first is Attempt.Ok) listOf(first) else listOf(first, (if (idx == 0) b else a).await())
        coroutineContext.cancelChildren()
        result
    }

    /**
     * 요청을 보낸다. [build] 는 모델마다 요청을 만든다 (비전 모델에만 화면 이미지를 붙이기 위해).
     * [prefer] 를 주면 그 모델을 먼저 쓴다 — 한 작업 안에서는 같은 모델을 계속 써서
     * 모델이 바뀌며 했던 일을 다시 하는 문제를 막는다.
     * [onSwitch] 는 다른 모델로 넘어갈 때 이유를 알려 준다.
     */
    suspend fun complete(
        requireVision: Boolean = false,
        /** 1.0.54 — 스크린샷을 첨부하는 스텝: 비전 모델을 앞세운다(없거나 실패하면 텍스트 모델 폴백 유지) */
        visionFirst: Boolean = false,
        prefer: String? = null,
        hedgeAfterMs: Long = 0L,
        attemptTimeoutMs: Long = 60_000L,
        coding: Boolean = false,
        domain: TaskDomain = TaskDomain.GENERAL,
        /** 1.0.45 — 로컬 AI 전용 대화방: 인터넷이 있어도 온디바이스·LAN 로컬 모델만 쓴다 */
        localOnly: Boolean = false,
        /** 1.0.47 — 초고속 의도 분류 결과 (있으면 분야별 전문 AI 우선 배정) */
        intent: IntentKind? = null,
        /** 1.0.123 — 이미 한도 걸린 모델 key — 재시도 루프에 다시 올리지 않는다 */
        excludeModels: Set<String> = emptySet(),
        /** 1.0.123 — 실측 1000ms 목표 정렬 + 타임아웃 가드 (단순 화면 조작 스텝에서 지정) */
        latencyTargetMs: Long? = null,
        onPick: (String) -> Unit = {},
        onSwitch: (String) -> Unit = {},
        build: suspend (ChainItem) -> LlmRequest,
    ): RouterReply {
        val effDomain = if (coding) TaskDomain.CODING else domain
        val effHedge = FastChatRoute.hedgeFor(effDomain, hedgeAfterMs)
        var cands = candidates(effDomain, coding, localOnly, intent)
        // 1.0.123 — 실측 1000ms 목표 정렬(단순 화면 조작): AVAILABLE 중 실측 빠른 모델 최우선 · 2500ms 초과 느린 모델은 뒤로 강등
        if (latencyTargetMs != null) cands = health.orderForTarget(cands, { it.key }, System.currentTimeMillis(), latencyTargetMs)
        if (requireVision) cands = cands.filter { it.vision }
        // 1.0.54 — 비전 모델을 먼저 앞세운다 (안정 정렬 · 비전 모델 안에서는 빠른 순서 유지 · 텍스트 모델은 폴백으로 남김)
        if (visionFirst) cands = cands.sortedBy { if (it.vision) 0 else 1 }
        if (cands.isEmpty()) {
            throw LlmException(
                ErrType.NO_KEY,
                if (requireVision) "이미지를 볼 수 있는 모델이 체인에 없습니다. 설정 → AI 엔진에서 화면을 볼 수 있는 모델을 켜 주세요."
                else "사용할 수 있는 모델이 없습니다. 설정 → AI 엔진에서 API 키를 넣고 모델을 켜 주세요."
            )
        }
        if (prefer != null) {
            val i = cands.indexOfFirst { it.key == prefer }
            // 1.0.54 — 스크린샷 첨부 스텝에서는 비전이 아닌 모델을 sticky 때문에 앞으로 당기지 않는다
            if (i > 0 && !(visionFirst && !cands[i].vision)) cands = listOf(cands[i]) + cands.filterIndexed { j, _ -> j != i }
        }
        // 1.0.123 — 이미 한도 걸린 모델은 재시도 목록에서 빼고 다음 순위(다른 상위 → 균형 → 빠른)로 즉시 캐스케이드
        if (excludeModels.isNotEmpty()) {
            cands = ModelRoutePlanner.cascadeWithout(cands, excludeModels)
            if (cands.isEmpty()) throw LlmException(ErrType.RATE_LIMIT, "한도에 걸린 모델을 빼면 지금 바로 쓸 수 있는 모델이 없어요. 잠시 후 다시 시도해 주세요.")
        }
        // 1.0.123 — 타임아웃 가드: 단순 화면 조작(목표 1000ms)에서는 응답 없는 모델 하나에 6~15초 묶이지 않게 상한을 낮춘다
        val attemptTimeoutMs = if (latencyTargetMs != null) minOf(attemptTimeoutMs, FAST_GUARD_TIMEOUT_MS) else attemptTimeoutMs
        // 1.0.36 — 스마트 모델 배정: 고른 모델과 이유를 상태 줄에 바로 알린다 (예: "코딩 특화 모델(codestral) 선택")
        runCatching { onPick(ModelSkills.selectionReason(effDomain, cands.first())) }
        val skipped = mutableListOf<String>()
        val rateLimited = mutableListOf<String>()
        val started = System.currentTimeMillis()
        var rounds = 0
        try {
            while (true) {
                rounds++
                for ((idx, item) in cands.withIndex()) {
                    val now = System.currentTimeMillis()
                    if (isCooling(item, now)) {
                        skipped += skipNote(item, now)
                        continue
                    }
                    val backup = if (effHedge > 0) cands.drop(idx + 1).firstOrNull { !isCooling(it, now) } else null
                    val results = if (backup != null) race(item, backup, effHedge, attemptTimeoutMs, onSwitch, build)
                    else listOf(attempt(item, attemptTimeoutMs, build))
                    results.filterIsInstance<Attempt.Ok>().firstOrNull()?.let { ok ->
                        runCatching { onPick(ModelSkills.selectionReason(effDomain, ok.item)) }
                        return RouterReply(ok.text, ok.item, ok.ms, skipped, ok.truncated, rateLimited.toList())
                    }
                    results.filterIsInstance<Attempt.Fail>().forEach { f ->
                        val name = ModelSkills.shortName(f.item.modelId)
                        skipped += "$name: ${f.why}"
                        // 1.0.123 — 한도로 건너뛴 모델 이름을 남긴다 (상위 모델 [A] 한도 → [B] 자동 전환 로그용)
                        if ((f.type == ErrType.RATE_LIMIT || f.type == ErrType.DAILY_LIMIT) && name !in rateLimited) rateLimited += name
                        // 1.0.52 — 없어진 모델(404)은 조용히 건너뛴다: 다음 모델이 답하므로 사용자에게 알릴 일이 아니다
                        if (cands.size > 1 && f.type != ErrType.NOT_FOUND) onSwitch("$name ${f.why} · 다음 AI로 이어갑니다")
                    }
                }
                _active.value = ""
                // 1.0.123 — 한도 걸린 모델을 기다렸다 재시도하지 않는다: 위 loop 에서 이미 모든 후보를 O(1) 로 건너뛰며 시도했다.
                //           전부 COOLDOWN 일 때만 가장 빨리 풀리는 untilMs 까지 최소 대기 후 1회 재시도, 하나라도 DISABLED 면 즉시 실패.
                if (!localOnly && isOffline()) throw LlmException(ErrType.NETWORK, NET_LOST_MESSAGE)
                val now = System.currentTimeMillis()
                val allCooling = cands.isNotEmpty() && cands.all { health.stateOf(it.key, now) == ModelHealthState.COOLDOWN }
                val wait = if (allCooling) (health.soonestCooldownUntil(now) ?: now) - now else Long.MAX_VALUE
                if (rounds < 2 && allCooling && wait in 0..ALL_COOLDOWN_MAX_WAIT_MS && now - started + wait < ALL_COOLDOWN_TOTAL_BUDGET_MS) {
                    onSwitch("모든 모델이 잠시 한도에 걸려 ${(wait / 1000) + 1}초 기다립니다")
                    delay(wait.coerceIn(200L, ALL_COOLDOWN_MAX_WAIT_MS))
                    continue
                }
                throw allFailed(skipped, cands)
            }
        } finally {
            _active.value = ""
        }
    }

    private fun skipNote(item: ChainItem, now: Long): String {
        val name = ModelSkills.shortName(item.modelId)
        if (isDead(item.key, now)) return "$name: ${friendlyReason(ErrType.NOT_FOUND)}"
        val st = _status.value[item.key]
        val sec = (((st?.cooldownUntil ?: now) - now) / 1000).coerceAtLeast(1)
        return "$name: ${st?.lastErrorType?.let { friendlyReason(it) } ?: "쉬는 중"} (${sec}초 뒤 다시 사용)"
    }

    private fun allFailed(skipped: List<String>, cands: List<ChainItem>): LlmException {
        // 1.0.52 — 모든 AI 가 연결 문제로 실패했으면 키·모델 탓으로 안내하지 않는다
        if (cands.isNotEmpty() && cands.none { it.providerId == Providers.LOCAL_ONDEVICE_ID } && cands.all { _status.value[it.key]?.lastErrorType == ErrType.NETWORK }) {
            return LlmException(ErrType.NETWORK, NET_LOST_MESSAGE)
        }
        val summary = skipped.distinct().takeLast(8).joinToString("\n• ", prefix = "• ")
        return LlmException(ErrType.RATE_LIMIT, "지금 답할 수 있는 AI가 없어요. 설정 → AI 엔진에서 키와 모델을 확인해 주세요.\n$summary")
    }

    /**
     * 1.0.48 — 실시간 SSE 스트리밍 라우팅 + **첫 토큰 헤지**.
     *  - 첫 글자가 [FastChatRoute.streamFirstTokenHedgeFor] (FAST 1.5초 · 그 외 3초) 안에 안 나오면
     *    즉시 다음 빠른 모델을 병렬로 붙여 먼저 첫 글자가 나오는 쪽을 채택한다(병렬 헤지 경주).
     *  - 실패한 모델은 바로 다음 모델로, 조각이 이미 흐른 뒤라면 받은 내용으로 마무리한다.
     *  - 한 번 첫 조각이 흐르기 시작한 모델은 끝까지 받는다(중간에 다른 모델 글과 섞지 않는다).
     * 1.0.52 — 경주 본체를 [StreamRace] 로 옮겼다. 한 모델의 오류가 경주 전체를 취소시키지 않는다.
     */
    suspend fun stream(
        requireVision: Boolean = false,
        prefer: String? = null,
        attemptTimeoutMs: Long = 90_000L,
        domain: TaskDomain = TaskDomain.GENERAL,
        localOnly: Boolean = false,
        intent: IntentKind? = null,
        /** 1.0.123 — 이미 한도 걸린 모델 key — 재시도 루프에 다시 올리지 않는다 */
        excludeModels: Set<String> = emptySet(),
        /** 1.0.52 — 첫 글자 헤지 시간·동시 모델 수·전체 한도를 직접 정할 때 (오래 생각하는 코딩 모델 등) */
        timing: StreamRaceTiming? = null,
        onPick: (String) -> Unit = {},
        onSwitch: (String) -> Unit = {},
        onRestart: () -> Unit = {},
        onDelta: suspend (String) -> Unit,
        build: suspend (ChainItem) -> LlmRequest,
    ): RouterReply {
        var cands = candidates(domain, false, localOnly, intent)
        if (requireVision) cands = cands.filter { it.vision }
            .ifEmpty { cands }
        if (cands.isEmpty()) {
            throw LlmException(ErrType.NO_KEY, "사용할 수 있는 모델이 없습니다. 설정 → AI 엔진에서 API 키를 넣고 모델을 켜 주세요.")
        }
        if (prefer != null) {
            val i = cands.indexOfFirst { it.key == prefer }
            if (i > 0) cands = listOf(cands[i]) + cands.filterIndexed { j, _ -> j != i }
        }
        if (excludeModels.isNotEmpty()) {
            cands = ModelRoutePlanner.cascadeWithout(cands, excludeModels)
            if (cands.isEmpty()) throw LlmException(ErrType.RATE_LIMIT, "한도에 걸린 모델을 빼면 지금 바로 쓸 수 있는 모델이 없어요. 잠시 후 다시 시도해 주세요.")
        }
        runCatching { onPick(ModelSkills.selectionReason(domain, cands.first())) }
        val skipped = mutableListOf<String>()
        val rateLimited = mutableListOf<String>()
        val started = System.currentTimeMillis()
        val firstTokenMs = FastChatRoute.streamFirstTokenHedgeFor(domain)
        val t = timing ?: StreamRaceTiming(
            hedgeMs = firstTokenMs, firstTokenTimeoutMs = attemptTimeoutMs, totalMs = FastChatRoute.STREAM_TOTAL_TIMEOUT_MS,
        )
        var rounds = 0
        try {
            while (true) {
                rounds++
                val usable = cands.filter { item ->
                    val now = System.currentTimeMillis()
                    if (isCooling(item, now)) {
                        skipped += skipNote(item, now)
                        false
                    } else true
                }
                if (usable.isNotEmpty()) {
                    val reply = raceStreams(usable, t, domain, build, skipped, rateLimited, onPick, onSwitch, onRestart, onDelta)
                    if (reply != null) return reply
                }
                if (!localOnly && isOffline()) throw LlmException(ErrType.NETWORK, NET_LOST_MESSAGE)
                val now = System.currentTimeMillis()
                // 1.0.123 — 한도 걸린 모델을 기다렸다 재시도하지 않는다: 전부 COOLDOWN 일 때만 짧게 대기
                val allCooling = cands.isNotEmpty() && cands.all { health.stateOf(it.key, now) == ModelHealthState.COOLDOWN }
                val wait = if (allCooling) (health.soonestCooldownUntil(now) ?: now) - now else Long.MAX_VALUE
                if (rounds < 2 && allCooling && wait in 0..ALL_COOLDOWN_MAX_WAIT_MS && now - started + wait < ALL_COOLDOWN_TOTAL_BUDGET_MS) {
                    onSwitch("모든 모델이 잠시 한도에 걸려 ${(wait / 1000) + 1}초 기다립니다")
                    delay(wait.coerceIn(200L, ALL_COOLDOWN_MAX_WAIT_MS))
                    continue
                }
                throw allFailed(skipped, cands)
            }
        } finally {
            _active.value = ""
        }
    }

    /** 1.0.52 — [StreamRace] 에 모델 호출·상태 기록을 연결한다 */
    private suspend fun raceStreams(
        cands: List<ChainItem>, timing: StreamRaceTiming, domain: TaskDomain,
        build: suspend (ChainItem) -> LlmRequest, skipped: MutableList<String>,
        rateLimited: MutableList<String>,
        onPick: (String) -> Unit, onSwitch: (String) -> Unit, onRestart: () -> Unit,
        onDelta: suspend (String) -> Unit,
    ): RouterReply? {
        val started = System.currentTimeMillis()
        val finish = java.util.concurrent.ConcurrentHashMap<String, String>()
        val won = StreamRace.run(
            items = cands,
            timing = timing,
            firstTokenTimeoutOf = { item ->
                if (item.providerId == Providers.LOCAL_ONDEVICE_ID) LocalLlmClient.localTimeout(timing.firstTokenTimeoutMs)
                else timing.firstTokenTimeoutMs
            },
            onStart = { item -> _active.value = app.catalog.labelFor(item) },
            onFail = { item, e ->
                val type = (e as? LlmException)?.type ?: ErrType.SERVER
                markFail(
                    item, type, e.message.orEmpty(),
                    if (e is LlmException) cooldownFor(e) else 5_000L,
                    if (e is LlmException) e.retryAfterSec else null,
                )
                val name = ModelSkills.shortName(item.modelId)
                skipped += "$name: ${reasonOf(e)}"
                if ((type == ErrType.RATE_LIMIT || type == ErrType.DAILY_LIMIT) && name !in rateLimited) rateLimited += name
                // 없어진 모델(404)은 다음 모델이 곧바로 이어받으므로 조용히 넘어간다
                if (cands.size > 1 && type != ErrType.NOT_FOUND) onSwitch("$name ${reasonOf(e)} · 다음 AI로 이어갑니다")
            },
            onHedge = { slow, next ->
                onSwitch("${ModelSkills.shortName(slow.modelId)} 첫 글자가 늦어 ${ModelSkills.shortName(next.modelId)} 에도 함께 물어봅니다")
            },
            onLose = { item, ms -> noteFirstToken(item, ms) },
            onRestart = onRestart,
            onDelta = onDelta,
        ) { item, emit ->
            val p = app.catalog.provider(item.providerId) ?: throw LlmException(ErrType.NO_KEY, "제공업체 없음")
            val req = build(item).let { r -> r.copy(onFinish = { f -> finish[item.key] = f; r.onFinish?.invoke(f) }) }
            app.catalog.clientFor(p).stream(p, app.catalog.keyFor(p.id), item.modelId, req, emit)
        } ?: return null
        val item = won.item
        val ms = System.currentTimeMillis() - started
        _active.value = app.catalog.labelFor(item)
        noteFirstToken(item, won.firstTokenMs)
        noteLatency(item.key, if (won.firstTokenMs > 0L) won.firstTokenMs else ms)
        if (!won.partial) {
            val okMs = if (won.firstTokenMs > 0L) won.firstTokenMs else ms
            health.onSuccess(item.key, okMs)
            // 1.0.129 — 스트리밍 성공도 attempt() 와 같은 auto-off 기록을 한다 (오류 연속 카운트 초기화 · 느린 모델 연속 2회 OFF)
            autoErrStreak.remove(item.key)
            val slowDecision = ModelAutoOffPolicy.onSuccess(autoSlowStreak[item.key] ?: 0, okMs)
            if (slowDecision.off) tryAutoOff(item, slowDecision.reason)
            else if (slowDecision.slowStreak > 0) autoSlowStreak[item.key] = slowDecision.slowStreak
            else autoSlowStreak.remove(item.key)
            update(item.key) { it.copy(lastMs = ms, ok = it.ok + 1, cooldownUntil = 0L, lastError = "", lastErrorType = null, rateLimit = false) }
        }
        app.settings.addUsage(item.key)
        runCatching { onPick(ModelSkills.selectionReason(domain, item)) }
        return RouterReply(won.text, item, ms, skipped.toList(), won.partial || isTruncatedFinish(finish[item.key].orEmpty()), rateLimited.toList())
    }

    /**
     * 1.0.52 — 긴 답(코드·보고서)을 끝까지 받는다: 출력 한도나 연결 끊김으로 잘리면 같은 모델에게 이어 쓰게 해서 하나로 합친다.
     * [onText] 에는 지금까지의 **전체 글**이 온다.
     */
    suspend fun streamLong(
        domain: TaskDomain,
        prefer: String? = null,
        intent: IntentKind? = null,
        requireVision: Boolean = false,
        timing: StreamRaceTiming? = null,
        maxParts: Int = LongAnswer.MAX_PARTS,
        onPick: (String) -> Unit = {},
        onSwitch: (String) -> Unit = {},
        onPart: (Int) -> Unit = {},
        onText: (String) -> Unit = {},
        build: suspend (ChainItem) -> LlmRequest,
    ): RouterReply {
        var kept = ""
        var last: RouterReply? = null
        var total = 0L
        for (part in 1..maxParts.coerceAtLeast(1)) {
            val base = kept
            val live = StringBuilder()
            if (part > 1) onPart(part)
            val reply = try {
                stream(
                    requireVision = requireVision, prefer = last?.item?.key ?: prefer, domain = domain, intent = intent, timing = timing,
                    onPick = if (part == 1) onPick else ({}), onSwitch = onSwitch,
                    onRestart = { live.setLength(0); onText(base) },
                    onDelta = { d -> live.append(d); onText(if (base.isEmpty()) live.toString() else LongAnswer.join(base, live.toString())) },
                ) { item ->
                    val r = build(item)
                    if (base.isEmpty()) r else r.copy(user = r.user + LongAnswer.continueBlock(base), raw = true, json = false)
                }
            } catch (e: LlmException) {
                // 이어쓰기가 막히면 지금까지 받은 글이라도 돌려준다
                last?.let { return it.copy(ms = total, truncated = true) }
                throw e
            }
            total += reply.ms
            val whole = if (base.isEmpty()) reply.text else LongAnswer.join(base, reply.text)
            last = reply.copy(text = whole, ms = total)
            if (!reply.truncated) return last
            // 이어 써도 늘지 않으면 더 부르지 않는다
            if (whole.length <= base.length + 20) return last
            kept = LongAnswer.keep(whole)
        }
        return last!!
    }

    /**
     * 1.0.24 — 깊게 생각하기: 특정 모델 하나에 직접 요청한다 (병렬 분석용).
     * 성공하면 응답 글, 실패하면 이유를 돌려주고 예외를 밖으로 던지지 않는다 (취소 제외).
     */
    suspend fun attemptParallel(
        item: ChainItem, timeoutMs: Long, build: suspend (ChainItem) -> LlmRequest,
    ): ParallelResult {
        val p = app.catalog.provider(item.providerId) ?: return ParallelResult(error = "제공업체 없음")
        if (!app.catalog.hasKey(p)) return ParallelResult(error = "API 키 없음")
        return when (val r = attempt(item, timeoutMs, build)) {
            is Attempt.Ok -> ParallelResult(text = r.text)
            is Attempt.Fail -> ParallelResult(error = r.why)
        }
    }

    private val warmedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * 첫 요청 전에 AI 서버와 미리 연결(TLS)을 맺어 둔다. 연결은 OkHttp 가 몇 분간 재사용하므로
     * 실제 요청에서 0.2~0.8초쯤 줄어든다.
     */
    fun prewarm() {
        val hosts = candidates().take(2).mapNotNull { app.catalog.provider(it.providerId)?.baseUrl }
            .filter { it.startsWith("http") }.distinct()
        if (hosts.isEmpty()) return
        app.appScope.launch(Dispatchers.IO) {
            hosts.forEach { url ->
                val now = System.currentTimeMillis()
                if (now - (warmedAt[url] ?: 0L) < 60_000L) return@forEach
                warmedAt[url] = now
                runCatching { app.http.newCall(Request.Builder().url(url).head().build()).execute().close() }
            }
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
            clearDead(item.key)
            // 1.0.123 — 연결 테스트 성공: DISABLED 었더라도 다시 AVAILABLE 로 되살리고 응답속도를 기록한다
            health.onConfigChanged()
            health.onSuccess(item.key, ms)
            update(item.key) { it.copy(lastMs = ms, ok = it.ok + 1, cooldownUntil = 0L, lastError = "", lastErrorType = null, rateLimit = false) }
            "성공 · ${ms}ms · ${text.take(80)}"
        } catch (e: LlmException) {
            health.onFailure(item.key, e.type, cooldownMs = cooldownFor(e), retryAfterSec = e.retryAfterSec)
            update(item.key) { it.copy(lastError = e.message.orEmpty(), lastErrorType = e.type, fail = it.fail + 1) }
            "실패 · ${e.message}"
        } catch (e: Exception) {
            "실패 · ${e.javaClass.simpleName}: ${e.message}"
        }
    }
}
