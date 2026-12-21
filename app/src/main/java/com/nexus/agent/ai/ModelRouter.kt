package com.nexus.agent.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.nexus.agent.NexusApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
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
)

data class RouterReply(val text: String, val item: ChainItem, val ms: Long, val skipped: List<String>)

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
    /** 1.0.48 — 스트리밍 첫 토큰(첫 글자)이 안 나오면 다음 모델을 병렬로 붙이는 시간: 기본 3초 (FAST 2.5초) */
    const val STREAM_FIRST_TOKEN_HEDGE_MS = 3_000L
    /**
     * 1.0.49 — 첫 토큰이 나온 뒤 스트리밍 전체를 허용하는 최대 시간(3분).
     * 첫 토큰 전에는 attemptTimeoutMs 를 적용하고, 첫 토큰 후에는 이 전체 시간까지 넉넉히 받는다.
     * (긴 답변을 쓰는 도중 짧은 attemptTimeoutMs 로 잘려 반쪽 답이 나오던 버그 수정)
     */
    const val STREAM_TOTAL_TIMEOUT_MS = 180_000L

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

    /** 1.0.48 — 스트리밍 첫 토큰 헤지 시간: FAST 2.5초 · 그 외 3초 */
    fun streamFirstTokenHedgeFor(domain: TaskDomain): Long =
        if (domain == TaskDomain.FAST) HEDGE_MS else STREAM_FIRST_TOKEN_HEDGE_MS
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

    /** 1.0.41 — 지금 오프라인인지 (웹 검색·외부 API 대신 로컬 채팅으로 직행하는 판단) */
    fun isOffline(): Boolean = !runCatching { isOnline() }.getOrDefault(true)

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
        _status.value = _status.value.mapValues { it.value.copy(cooldownUntil = 0L) }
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
    fun candidates(domain: TaskDomain, coding: Boolean = false, localOnly: Boolean = false, intent: IntentKind? = null): List<ChainItem> {
        val s = app.settings
        val effDomain = if (coding) TaskDomain.CODING else domain
        val chain = s.chain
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
            if (!online) return ModelRoutePlanner.forNetwork(spread(list), online = false, localItem = localItem, baseUrlOf = baseUrlOf)
            return spread(list)
        }
        val enabled = usable.filter { it.enabled }
        val base = if (effDomain == TaskDomain.CODING) codingCandidates(enabled) else enabled
        val ordered = spread(base)
        // 1.0.47 — 초고속 의도 분류에 맞는 전문 AI 를 맨 앞으로 (온라인일 때만 재정렬)
        val byIntent = if (online && intent != null && intent != IntentKind.UNKNOWN) FastIntentRouter.order(ordered, intent) else ordered
        // 1.0.41 — 오프라인: 온라인 API(Gemini 등)를 불러 타임아웃 나지 않도록 온디바이스·LAN 로컬 서버만 남긴다
        return ModelRoutePlanner.forNetwork(byIntent, online, localItem, baseUrlOf)
    }

    /**
     * 1.0.22 — 코딩 요청 라우팅.
     *  - 체인의 사용 가능한 모델 중 Claude 가 있으면 최우선
     *  - 없거나 Claude 가 실패하면 무료 코딩 특화 모델(OpenRouter :free 코더, Qwen Coder, Devstral, StarCoder 등)
     *  - 키가 등록된 제공업체의 카탈로그에 무료 코딩 모델이 있으면 체인에 없어도 폴백 후보로 채운다 (체인 항목 다음)
     *  - 나머지 일반 체인
     */
    private fun codingCandidates(enabled: List<ChainItem>): List<ChainItem> {
        fun freeOf(item: ChainItem): Boolean {
            if (item.modelId.endsWith(":free") || item.modelId == "openrouter/free") return true
            val info = app.catalog.models(item.providerId).firstOrNull { it.id == item.modelId }
            return info?.free == true
        }
        val inChain = enabled.map { RouteCandidate(it, freeOf(it)) }
        val keys = inChain.map { it.item.key }.toSet()
        val extras = mutableListOf<RouteCandidate>()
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
        class Ok(val text: String, val item: ChainItem, val ms: Long) : Attempt
        class Fail(val why: String) : Attempt
    }

    private fun isCooling(item: ChainItem, now: Long = System.currentTimeMillis()): Boolean =
        (_status.value[item.key]?.cooldownUntil ?: 0L) > now

    private fun markFail(item: ChainItem, type: ErrType, msg: String, cd: Long) {
        update(item.key) {
            it.copy(cooldownUntil = System.currentTimeMillis() + cd, lastError = msg, lastErrorType = type, fail = it.fail + 1)
        }
    }

    /** 모델 하나에 한 번 요청한다. 취소 말고는 예외를 밖으로 던지지 않는다. */
    private suspend fun attempt(item: ChainItem, timeoutMs: Long, build: suspend (ChainItem) -> LlmRequest): Attempt {
        val p = app.catalog.provider(item.providerId) ?: return Attempt.Fail("${item.modelId}: 제공업체 없음")
        _active.value = app.catalog.labelFor(item)
        val t0 = System.currentTimeMillis()
        // 1.0.40 — 온디바이스 로컬 AI 는 첫 모델 로드·생성이 느려서 타임아웃을 넉넉히 준다
        val effTimeoutMs = if (item.providerId == Providers.LOCAL_ONDEVICE_ID) LocalLlmClient.localTimeout(timeoutMs) else timeoutMs
        return try {
            val req = build(item)
            val text = withTimeout(effTimeoutMs) {
                app.catalog.clientFor(p).complete(p, app.catalog.keyFor(p.id), item.modelId, req)
            }
            val ms = System.currentTimeMillis() - t0
            update(item.key) { it.copy(lastMs = ms, ok = it.ok + 1, cooldownUntil = 0L, lastError = "", lastErrorType = null) }
            app.settings.addUsage(item.key)
            Attempt.Ok(text, item, ms)
        } catch (e: TimeoutCancellationException) {
            // 바깥 작업 자체가 끝난 경우라면 그대로 취소를 전달한다
            currentCoroutineContext().ensureActive()
            val msg = "응답이 ${effTimeoutMs / 1000}초 넘게 없음"
            markFail(item, ErrType.NETWORK, msg, 20_000L)
            Attempt.Fail("${item.modelId}: $msg")
        } catch (e: CancellationException) {
            throw e
        } catch (e: LlmException) {
            markFail(item, e.type, e.message.orEmpty(), cooldownFor(e))
            Attempt.Fail("${item.modelId}: ${e.message.orEmpty().take(120)}")
        } catch (e: Exception) {
            markFail(item, ErrType.SERVER, e.message.orEmpty(), 5_000L)
            Attempt.Fail("${item.modelId}: ${e.javaClass.simpleName} ${e.message.orEmpty().take(100)}")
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
        onSwitch("${primary.modelId} 응답이 늦어 ${backup.modelId} 에도 함께 물어봅니다")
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
        prefer: String? = null,
        hedgeAfterMs: Long = 0L,
        attemptTimeoutMs: Long = 60_000L,
        coding: Boolean = false,
        domain: TaskDomain = TaskDomain.GENERAL,
        /** 1.0.45 — 로컬 AI 전용 대화방: 인터넷이 있어도 온디바이스·LAN 로컬 모델만 쓴다 */
        localOnly: Boolean = false,
        /** 1.0.47 — 초고속 의도 분류 결과 (있으면 분야별 전문 AI 우선 배정) */
        intent: IntentKind? = null,
        onPick: (String) -> Unit = {},
        onSwitch: (String) -> Unit = {},
        build: suspend (ChainItem) -> LlmRequest,
    ): RouterReply {
        val effDomain = if (coding) TaskDomain.CODING else domain
        val effHedge = FastChatRoute.hedgeFor(effDomain, hedgeAfterMs)
        var cands = candidates(effDomain, coding, localOnly, intent)
        if (requireVision) cands = cands.filter { it.vision }
        if (cands.isEmpty()) {
            throw LlmException(
                ErrType.NO_KEY,
                if (requireVision) "이미지를 볼 수 있는 모델이 체인에 없습니다. 설정 → AI 엔진에서 화면을 볼 수 있는 모델을 켜 주세요."
                else "사용할 수 있는 모델이 없습니다. 설정 → AI 엔진에서 API 키를 넣고 모델을 켜 주세요."
            )
        }
        if (prefer != null) {
            val i = cands.indexOfFirst { it.key == prefer }
            if (i > 0) cands = listOf(cands[i]) + cands.filterIndexed { j, _ -> j != i }
        }
        // 1.0.36 — 스마트 모델 배정: 고른 모델과 이유를 상태 줄에 바로 알린다 (예: "코딩 특화 모델(codestral) 선택")
        runCatching { onPick(ModelSkills.selectionReason(effDomain, cands.first())) }
        val skipped = mutableListOf<String>()
        val started = System.currentTimeMillis()
        var rounds = 0
        try {
            while (true) {
                rounds++
                for ((idx, item) in cands.withIndex()) {
                    val now = System.currentTimeMillis()
                    if (isCooling(item, now)) {
                        val st = _status.value[item.key]!!
                        skipped += "${item.modelId}: 쉬는 중 ${(st.cooldownUntil - now) / 1000}초 (${st.lastError.take(60)})"
                        continue
                    }
                    val backup = if (effHedge > 0) cands.drop(idx + 1).firstOrNull { !isCooling(it, now) } else null
                    val results = if (backup != null) race(item, backup, effHedge, attemptTimeoutMs, onSwitch, build)
                    else listOf(attempt(item, attemptTimeoutMs, build))
                    results.filterIsInstance<Attempt.Ok>().firstOrNull()?.let { ok ->
                        runCatching { onPick(ModelSkills.selectionReason(effDomain, ok.item)) }
                        return RouterReply(ok.text, ok.item, ok.ms, skipped)
                    }
                    results.filterIsInstance<Attempt.Fail>().forEach { f ->
                        skipped += f.why
                        if (cands.size > 1) onSwitch(f.why)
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
        } finally {
            _active.value = ""
        }
    }

    /** 1.0.48 — 스트리밍 첫 토큰 헤지 경주에 참여하는 시도 하나 */
    private class StreamRun(val item: ChainItem, val startedAt: Long) {
        val deltas = Channel<String>(Channel.UNLIMITED)
        @Volatile var gotFirst = false
        val acc = StringBuilder()
    }
    private sealed interface StreamEvent {
        class First(val run: StreamRun) : StreamEvent
        class Done(val run: StreamRun, val result: Result<RouterReply>) : StreamEvent
    }

    /** 1.0.48 — 모델 하나의 스트림을 돌리며 첫 조각이 오는 순간 [StreamEvent.First], 끝나면 [StreamEvent.Done] 을 옮긴다 */
    private fun CoroutineScope.launchStreamRun(
        run: StreamRun, timeoutMs: Long, domain: TaskDomain,
        build: suspend (ChainItem) -> LlmRequest, events: Channel<StreamEvent>,
    ): Job = launch {
        val item = run.item
        val res: Result<RouterReply> = try {
            val p = app.catalog.provider(item.providerId) ?: throw LlmException(ErrType.NO_KEY, "제공업체 없음")
            val effTimeout = if (item.providerId == Providers.LOCAL_ONDEVICE_ID) LocalLlmClient.localTimeout(timeoutMs) else timeoutMs
            val req = build(item)
            val first = CompletableDeferred<Unit>()
            val streamJob = async {
                app.catalog.clientFor(p).stream(p, app.catalog.keyFor(p.id), item.modelId, req) { delta ->
                    run.acc.append(delta)
                    if (!run.gotFirst) {
                        run.gotFirst = true
                        runCatching { first.complete(Unit) }
                        events.trySend(StreamEvent.First(run))
                    }
                    run.deltas.trySend(delta)
                }
            }
            // ① 1.0.49 — 첫 토큰이 나오기 전까지만 attemptTimeoutMs 적용
            val firstReady = withTimeoutOrNull(effTimeout) {
                select<Boolean> {
                    first.onAwait { true }
                    streamJob.onAwait { false }
                }
            }
            if (firstReady == null) {
                streamJob.cancel(CancellationException("첫 토큰 ${effTimeout}ms 초과"))
                throw LlmException(ErrType.NETWORK, "응답이 ${timeoutMs / 1000}초 넘게 없음")
            }
            // ② 1.0.49 — 첫 토큰이 나온 뒤에는 전체 최대 180초(3분)까지 넉넉히 허용.
            //          중간에 멈추는 것만 LlmClients 의 readTimeout / 유휴 판정이 처리한다.
            val text = withTimeoutOrNull(FastChatRoute.STREAM_TOTAL_TIMEOUT_MS) { streamJob.await() }
                ?: run {
                    streamJob.cancel(CancellationException("스트리밍 전체 초과"))
                    throw LlmException(ErrType.NETWORK, "긴 응답이 ${FastChatRoute.STREAM_TOTAL_TIMEOUT_MS / 1000}초를 넘어 끊었어요")
                }
            if (text.isBlank()) throw LlmException(ErrType.EMPTY, "응답이 비어 있음")
            val ms = System.currentTimeMillis() - run.startedAt
            update(item.key) { it.copy(lastMs = ms, ok = it.ok + 1, cooldownUntil = 0L, lastError = "", lastErrorType = null) }
            app.settings.addUsage(item.key)
            Result.success(RouterReply(text, item, ms, emptyList()))
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Result.failure(LlmException(ErrType.NETWORK, "응답이 ${timeoutMs / 1000}초 넘게 없음"))
        } catch (e: LlmException) {
            Result.failure(e)
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            // 첫 토큰 타임아웃 등으로 이 시도만 취소된 경우 → 실패 결과로 정환
            Result.failure(LlmException(ErrType.NETWORK, "응답이 ${timeoutMs / 1000}초 넘게 없음"))
        } catch (e: Exception) {
            Result.failure(e)
        }
        events.trySend(StreamEvent.Done(run, res))
    }

    /**
     * 1.0.48 — 실시간 SSE 스트리밍 라우팅 + **첫 토큰 헤지**.
     *  - 첫 글자가 [FastChatRoute.streamFirstTokenHedgeFor] (FAST 2.5초 · 그 외 3초) 안에 안 나오면
     *    즉시 다음 빠른 모델을 병렬로 붙여 먼저 첫 글자가 나오는 쪽을 채택한다(병렬 헤지 경주).
     *  - 실패한 모델은 바로 다음 모델로, 조각이 이미 흐른 뒤라면 받은 내용으로 마무리한다.
     *  - 한 번 첫 조각이 흐르기 시작한 모델은 끝까지 받는다(중간에 다른 모델 글과 섞지 않는다).
     */
    suspend fun stream(
        requireVision: Boolean = false,
        prefer: String? = null,
        attemptTimeoutMs: Long = 90_000L,
        domain: TaskDomain = TaskDomain.GENERAL,
        localOnly: Boolean = false,
        intent: IntentKind? = null,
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
        runCatching { onPick(ModelSkills.selectionReason(domain, cands.first())) }
        val skipped = mutableListOf<String>()
        val started = System.currentTimeMillis()
        val firstTokenMs = FastChatRoute.streamFirstTokenHedgeFor(domain)
        var rounds = 0
        try {
            while (true) {
                rounds++
                val usable = cands.filter { item ->
                    val now = System.currentTimeMillis()
                    if (isCooling(item, now)) {
                        val st = _status.value[item.key]!!
                        skipped += "${item.modelId}: 쉬는 중 ${(st.cooldownUntil - now) / 1000}초"
                        false
                    } else true
                }
                if (usable.isNotEmpty()) {
                    val reply = streamWithFirstTokenHedge(
                        usable, firstTokenMs, attemptTimeoutMs, domain, build, skipped,
                        onPick, onSwitch, onRestart, onDelta,
                    )
                    if (reply != null) return reply
                }
                val now = System.currentTimeMillis()
                val soonest = cands.minOf { _status.value[it.key]?.cooldownUntil ?: 0L }
                val wait = soonest - now
                if (rounds < 3 && wait in 0..20_000 && now - started + wait < 60_000) {
                    onSwitch("모든 모델이 잠시 한도에 걸려 ${(wait / 1000) + 1}초 기다립니다")
                    delay(wait.coerceAtLeast(500))
                    continue
                }
                val summary = skipped.distinct().takeLast(8).joinToString("\n• ", prefix = "• ")
                throw LlmException(ErrType.RATE_LIMIT, "사용 가능한 모델이 모두 실패했습니다.\n$summary")
            }
        } finally {
            _active.value = ""
        }
    }

    /**
     * 1.0.48 — 첫 토큰 헤지 경주 본체.
     *  ① 1순위 모델을 바로 시작하고 [firstTokenMs] 동안 첫 글자를 기다린다(그 전에 에러가 나면 바로 다음 후보).
     *  ② 시간 안에 첫 글자가 없으면 다음 후보를 병렬로 붙여, 먼저 첫 글자를 내는 쪽을 우승자로 채택한다.
     *  ③ 우승자의 조각을 [onDelta] 로 흘려보내며 끝까지 받는다. 우승자가 중간에 실패하면 남은 후보로 계속.
     */
    private suspend fun streamWithFirstTokenHedge(
        cands: List<ChainItem>,
        firstTokenMs: Long,
        attemptTimeoutMs: Long,
        domain: TaskDomain,
        build: suspend (ChainItem) -> LlmRequest,
        skipped: MutableList<String>,
        onPick: (String) -> Unit,
        onSwitch: (String) -> Unit,
        onRestart: () -> Unit,
        onDelta: suspend (String) -> Unit,
    ): RouterReply? = coroutineScope {
        val events = Channel<StreamEvent>(Channel.UNLIMITED)
        val jobs = HashMap<StreamRun, Job>()
        val queue = ArrayDeque(cands)

        fun start(item: ChainItem): StreamRun {
            val run = StreamRun(item, System.currentTimeMillis())
            _active.value = app.catalog.labelFor(item)
            jobs[run] = launchStreamRun(run, attemptTimeoutMs, domain, build, events)
            return run
        }

        fun stopRun(run: StreamRun) {
            jobs.remove(run)?.cancel()
            run.deltas.close()
        }

        fun recordFail(run: StreamRun, err: Throwable?) {
            val item = run.item
            when (err) {
                is LlmException -> markFail(item, err.type, err.message.orEmpty(), cooldownFor(err))
                null -> Unit
                else -> markFail(item, ErrType.SERVER, err.message.orEmpty(), 5_000L)
            }
            skipped += "${item.modelId}: ${err?.message?.take(120) ?: "실패"}"
            if (cands.size > 1) onSwitch("${item.modelId} 실패 · 다음 모델로 전환")
        }

        fun replyOf(r: Result<RouterReply>): RouterReply {
            val rr = r.getOrThrow()
            runCatching { onPick(ModelSkills.selectionReason(domain, rr.item)) }
            return RouterReply(rr.text, rr.item, rr.ms, skipped.toList())
        }

        /** 우승자의 버퍼된 조각부터 흘려보내고 Done 을 기다린다 */
        suspend fun forwardWinner(run: StreamRun, known: Result<RouterReply>? = null): Result<RouterReply> {
            _active.value = app.catalog.labelFor(run.item)
            var outcome = known
            val collect = launch {
                runCatching { for (d in run.deltas) onDelta(d) }
            }
            while (outcome == null) {
                val ev = events.receive()
                if (ev is StreamEvent.Done && ev.run === run) outcome = ev.result
            }
            run.deltas.close()
            collect.join()
            return outcome
        }

        while (queue.isNotEmpty()) {
            val primary = start(queue.removeFirst())
            // ① 1순위 모델의 첫 토큰을 firstTokenMs 동안 기다린다
            val deadline = System.currentTimeMillis() + firstTokenMs
            var primaryFirst = false
            var primaryKnown: Result<RouterReply>? = null
            while (true) {
                val waitMs = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
                val ev = withTimeoutOrNull(waitMs) { events.receive() }
                if (ev == null) break // 첫 토큰 시간 초과
                when (ev) {
                    is StreamEvent.First -> if (ev.run === primary) { primaryFirst = true; break }
                    is StreamEvent.Done -> if (ev.run === primary) {
                        primaryKnown = ev.result
                        primaryFirst = ev.result.isSuccess
                        if (ev.result.isFailure) recordFail(primary, ev.result.exceptionOrNull())
                        break
                    }
                }
            }
            if (primaryKnown != null && !primaryFirst) { onRestart(); continue }
            if (primaryFirst) {
                val res = forwardWinner(primary, primaryKnown)
                if (res.isSuccess) return@coroutineScope replyOf(res)
                recordFail(primary, res.exceptionOrNull())
                val partial = cleanModelText(primary.acc.toString())
                if (primary.acc.isNotEmpty() && partial.isNotBlank()) {
                    return@coroutineScope RouterReply(partial, primary.item, System.currentTimeMillis() - primary.startedAt, skipped.toList())
                }
                onRestart()
                continue
            }
            // ② 첫 토큰 시간 초과 — 다음 후보가 없으면 그냥 끝까지 기다린다
            if (queue.isEmpty()) {
                val res = forwardWinner(primary)
                if (res.isSuccess) return@coroutineScope replyOf(res)
                recordFail(primary, res.exceptionOrNull())
                val partial = cleanModelText(primary.acc.toString())
                if (primary.acc.isNotEmpty() && partial.isNotBlank()) {
                    return@coroutineScope RouterReply(partial, primary.item, System.currentTimeMillis() - primary.startedAt, skipped.toList())
                }
                onRestart()
                continue
            }
            val backup = start(queue.removeFirst())
            onSwitch("${primary.item.modelId} 첫 글자가 늦어 ${backup.item.modelId} 에도 함께 물어봅니다")
            // ③ 병렬 헤지: 먼저 첫 글자를 내는 쪽이 우승
            var win: StreamRun? = null
            var winKnown: Result<RouterReply>? = null
            val alive = mutableListOf(primary, backup)
            while (win == null && alive.isNotEmpty()) {
                val ev = events.receive()
                when (ev) {
                    is StreamEvent.First -> if (ev.run in alive) win = ev.run
                    is StreamEvent.Done -> if (ev.run in alive) {
                        if (ev.result.isSuccess) { win = ev.run; winKnown = ev.result }
                        else { alive -= ev.run; recordFail(ev.run, ev.result.exceptionOrNull()) }
                    }
                }
            }
            if (win == null) { onRestart(); continue }
            val winner = win
            alive.filter { it !== winner }.forEach { stopRun(it) }
            val res = forwardWinner(winner, winKnown)
            if (res.isSuccess) return@coroutineScope replyOf(res)
            recordFail(winner, res.exceptionOrNull())
            val partial = cleanModelText(winner.acc.toString())
            if (winner.acc.isNotEmpty() && partial.isNotBlank()) {
                return@coroutineScope RouterReply(partial, winner.item, System.currentTimeMillis() - winner.startedAt, skipped.toList())
            }
            onRestart()
        }
        return@coroutineScope null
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
