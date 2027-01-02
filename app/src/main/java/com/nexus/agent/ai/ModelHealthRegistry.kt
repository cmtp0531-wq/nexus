package com.nexus.agent.ai

import java.util.Calendar
import java.util.PriorityQueue

/**
 * 1.0.123 — 모델 역할 버킷: 상위(생각) · 균형 · 빠름(조작)
 *  - 같은 역할의 AVAILABLE 이 없으면 다른 역할의 AVAILABLE 로 즉시 넘어간다(예: SMART → BALANCED → FAST).
 */
enum class ModelRole { SMART, BALANCED, FAST }

/** 1.0.123 — 모델 상태 3종 */
enum class ModelHealthState { AVAILABLE, COOLDOWN, DISABLED }

/** 모델 하나의 건강 상태 (해시맵 O(1) 조회용 레코드) */
data class ModelHealthRecord(
    val key: String,
    val role: ModelRole = ModelRole.BALANCED,
    /** 사용자 우선순위 — 낮을수록 앞 (체인 순서) */
    val priority: Int = 0,
    val state: ModelHealthState = ModelHealthState.AVAILABLE,
    /** COOLDOWN 이 풀리는 시각 (epoch ms) — now >= untilMs 면 자동 AVAILABLE 복귀 */
    val untilMs: Long = 0L,
    val reason: String = "",
    /** 실측 응답속도 지수이동평균 (EMA ms) — 0 이면 아직 측정 전 */
    val avgLatencyMs: Long = 0L,
    val samples: Int = 0,
    val ok: Int = 0,
    val fail: Int = 0,
    val lastType: ErrType? = null,
    /** 내부 버전 — 버킷 힙의 오래된 항목을 O(1) 로 판별 */
    val rev: Long = 0L,
)

/** 가능 / 대기 / 제외 개수 */
data class HealthCounts(val available: Int = 0, val cooldown: Int = 0, val disabled: Int = 0)

/**
 * 1.0.126 — 자동 스위치 OFF 판정 결과 (순수 Kotlin · 단위 테스트 대상).
 *  · [off] = true 면 이 모델의 스위치(Settings.chain 의 enabled)를 끄고 [reason] 을 사유 칩으로 보여 준다.
 */
data class ModelAutoOffDecision(
    val off: Boolean,
    val reason: String = "",
    val errorStreak: Int = 0,
    val slowStreak: Int = 0,
)

/**
 * 1.0.126 — 사용자 지시: "모델 ai엔진 그거 요청오류나 많이 기다려야하면 자동으로 스위치 꺼놔".
 *
 *  자동 스위치 OFF 조건 (순수 함수):
 *   · 치명적/반복 요청 오류: 401(AUTH)·403·404(NOT_FOUND)·키 없음(NO_KEY) → [FATAL_ERROR_LIMIT](1회) 즉시 OFF
 *   · 일반 요청 오류(400·500·502·503·타임아웃·번 응답) 연속 [ERROR_STREAK_LIMIT](3회) → OFF
 *   · 과도한 지연: 연속 [SLOW_STREAK_LIMIT](2회) 이상 avgLatencyMs >= [SLOW_LATENCY_MS](6000ms) → OFF
 *   · 429/일 한도([ModelAutoOffPolicy.isTemporaryLimit]) 는 기존처럼 COOLDOWN 만 — 스위치 OFF 금지 (진짜 고장·느림만 끔)
 *   · 안전장치: 활성화된 마지막 1개 모델은 절대 자동 OFF 하지 않는다 (호출부 [ModelRouter.tryAutoOff] 가 검사)
 */
object ModelAutoOffPolicy {
    const val FATAL_ERROR_LIMIT = 1
    const val ERROR_STREAK_LIMIT = 3
    const val SLOW_LATENCY_MS = 6_000L
    const val SLOW_STREAK_LIMIT = 2

    /** 429/일 한도 — 일시적 쿨다운만, 스위치 OFF 안 함 */
    fun isTemporaryLimit(type: ErrType): Boolean = type == ErrType.RATE_LIMIT || type == ErrType.DAILY_LIMIT

    /** 치명적 오류 — 1회만 나도 즉시 OFF (401·403·404·키 없음) */
    fun isFatalType(type: ErrType): Boolean = type == ErrType.AUTH || type == ErrType.NOT_FOUND || type == ErrType.NO_KEY

    /** 실패 1회 반영 → 자동 OFF 판정. [prevStreak] 는 연속 오류 횟수(성공하면 0 으로 초기화) */
    fun onFailure(prevStreak: Int, type: ErrType, latencyMs: Long = 0L): ModelAutoOffDecision {
        if (isTemporaryLimit(type)) return ModelAutoOffDecision(false, errorStreak = prevStreak)
        val streak = prevStreak.coerceAtLeast(0) + 1
        val limit = if (isFatalType(type)) FATAL_ERROR_LIMIT else ERROR_STREAK_LIMIT
        if (streak < limit) return ModelAutoOffDecision(false, "", errorStreak = streak)
        val reason = when (type) {
            ErrType.NOT_FOUND -> "404 지원 안 함"
            ErrType.AUTH -> "인증 오류로 자동 꺼짐"
            ErrType.NO_KEY -> "키 없음으로 자동 꺼짐"
            ErrType.NETWORK -> if (latencyMs >= SLOW_LATENCY_MS) "지연 6초+로 자동 꺼짐" else "오류 ${streak}회로 자동 꺼짐"
            else -> "오류 ${streak}회로 자동 꺼짐"
        }
        return ModelAutoOffDecision(true, reason, errorStreak = streak)
    }

    /** 성공 1회 반영 → 과도한 지연 연속 횟수 판정. 6000ms 이상이 연속 2회면 OFF */
    fun onSuccess(prevSlowStreak: Int, latencyMs: Long): ModelAutoOffDecision {
        if (latencyMs >= SLOW_LATENCY_MS) {
            val s = prevSlowStreak.coerceAtLeast(0) + 1
            val off = s >= SLOW_STREAK_LIMIT
            return ModelAutoOffDecision(off, if (off) "지연 6초+로 자동 꺼짐" else "", slowStreak = s)
        }
        return ModelAutoOffDecision(false, "", slowStreak = 0)
    }

    /** 모델 목록 옆에 보여 줄 짧은 사유 칩 문구 (최대 24자) */
    fun chipLabel(reason: String): String {
        val one = reason.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= 24) one else one.take(23).trimEnd() + "…"
    }
}

/**
 * 1.0.123 — 초고속 O(1) 모델 상태 머신 `ModelHealthRegistry` (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 *  사용자 요청: "모델을 사용못하면 다시 검토하지 말고 좀 기다리면 되는거나 지금 바로 가능한 걸로 돌려야지. 500개 정도 있는데 더 효율적으로"
 *
 *  ① 3상태 분류 — 모델 key(provider/model)별 HashMap O(1) 조회
 *    · [ModelHealthState.AVAILABLE] : 지금 바로 사용 가능. 실측 평균 응답속도(EMA) + 역할 적합도 + 우선순위로 정렬
 *    · [ModelHealthState.COOLDOWN]  : 429/일시적 한도. untilMs 전까지 **네트워크 호출 없이 O(1) 즉시 건너뜀** — 만료 시 자동 AVAILABLE 복귀
 *    · [ModelHealthState.DISABLED]  : 404/인증·키 없음 등 영구 불가. 설정(키·모델 목록)이 바뀔 때까지 다시 검토·호출하지 않는다
 *  ② 즉시 선택 — 역할별 우선순위 힙(버킷)에서 최우선 AVAILABLE 을 O(1)~O(log n) 로 고른다 (500개여도 매 요청 전수 재검토 없음)
 *    · 같은 역할 AVAILABLE 이 0개면 다른 역할 AVAILABLE 로 즉시 폴백
 *    · 실측 avgLatencyMs <= [LATENCY_TARGET_MS] (1000ms) 인 빠른 모델을 최우선, 실측 > [SLOW_LATENCY_MS] (2500ms) 느린 모델은
 *      +[SLOW_PENALTY_MS] 강등해 다른 빠른 AVAILABLE 이 없을 때만 쓰인다
 *    · 모든 후보가 COOLDOWN 일 때만 [soonestCooldownUntil] 까지 최소 대기 (그 외에는 즉시 실패/다음 후보)
 *  ③ 모든 공개 메서드는 스레드 안전(synchronized).
 */
class ModelHealthRegistry(private val clock: () -> Long = { System.currentTimeMillis() }) {

    companion object {
        /** 1.0.123 — 화면 반응속도 목표 (1000ms) */
        const val LATENCY_TARGET_MS = 1000L
        /** 1.0.123 — 이보다 느린(실측) 모델은 뒤로 강등 */
        const val SLOW_LATENCY_MS = 2500L
        /** 아직 측정 전인 모델의 기본 점수 — 1000ms 목표보다 약간 뒤, 2500ms 느린 모델보다는 앞 */
        const val DEFAULT_LATENCY_MS = 1400L
        /** 실측 2500ms 초과 느린 모델에 더하는 강등 가점 */
        const val SLOW_PENALTY_MS = 10_000L
        /** 사용자 우선순위(체인 순서) 1칸당 가점 (ms) */
        const val PRIORITY_WEIGHT_MS = 1L
        const val MAX_PRIORITY_MS = 300
        /** 429 분당 한도 기본 쿨다운 (15~60초 범위) */
        const val RATE_LIMIT_DEFAULT_COOLDOWN_MS = 20_000L
        const val RATE_LIMIT_MIN_COOLDOWN_MS = 5_000L
        const val RATE_LIMIT_MAX_COOLDOWN_MS = 120_000L
        /** 일 한도는 다음 리셋까지 (최소 10분 ~ 최대 24시간) */
        const val DAILY_LIMIT_MIN_COOLDOWN_MS = 10 * 60_000L
        const val DAILY_LIMIT_MAX_COOLDOWN_MS = 24 * 60 * 60_000L

        /** 같은 역할이 비면 넘어갈 다른 역할 순서 */
        val ROLE_FALLBACK: Map<ModelRole, List<ModelRole>> = mapOf(
            ModelRole.SMART to listOf(ModelRole.SMART, ModelRole.BALANCED, ModelRole.FAST),
            ModelRole.BALANCED to listOf(ModelRole.BALANCED, ModelRole.FAST, ModelRole.SMART),
            ModelRole.FAST to listOf(ModelRole.FAST, ModelRole.BALANCED, ModelRole.SMART),
        )

        /** 1.0.123 — 모델 등급(FastIntentRouter.premiumTier)에 따른 역할 버킷: Gemini Pro·Claude·GPT 상위 = SMART, Gemini Flash = BALANCED, 기타 = FAST */
        fun roleFor(providerId: String, modelId: String): ModelRole {
            val tier = FastIntentRouter.premiumTier(ChainItem(providerId, modelId, vision = false))
            return when {
                tier <= 2 -> ModelRole.SMART
                tier == 3 -> ModelRole.BALANCED
                else -> ModelRole.FAST
            }
        }

        /** 다음 자정(일 한도 리셋)까지 남은 ms */
        fun untilNextDailyReset(nowMs: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_MONTH, 1)
            }
            return (cal.timeInMillis - nowMs).coerceAtLeast(60_000L)
        }
    }

    private data class Entry(val key: String, val rev: Long, val score: Long) : Comparable<Entry> {
        override fun compareTo(other: Entry): Int {
            val c = score.compareTo(other.score)
            return if (c != 0) c else key.compareTo(other.key)
        }
    }

    private val lock = Any()
    private val records = HashMap<String, ModelHealthRecord>(1024)
    private val buckets = HashMap<ModelRole, PriorityQueue<Entry>>(4)
    private var revSeq = 0L

    // ─────────── 등록 · 조회 ───────────

    /** 모델을 등록한다(이미 있으면 역할·우선순위만 갱신). 상태는 유지된다. */
    fun ensure(key: String, role: ModelRole, priority: Int): ModelHealthRecord = synchronized(lock) {
        val cur = records[key]
        if (cur == null) {
            val r = ModelHealthRecord(key = key, role = role, priority = priority, rev = ++revSeq)
            records[key] = r
            if (r.state == ModelHealthState.AVAILABLE) push(r)
            r
        } else if (cur.role != role || cur.priority != priority) {
            val r = cur.copy(role = role, priority = priority, rev = ++revSeq)
            records[key] = r
            if (r.state == ModelHealthState.AVAILABLE) push(r)
            r
        } else cur
    }

    /** 등록된 모든 모델 수 */
    fun size(): Int = synchronized(lock) { records.size }

    fun record(key: String): ModelHealthRecord? = synchronized(lock) { records[key] }

    fun stateOf(key: String, now: Long = clock()): ModelHealthState = synchronized(lock) {
        val r = records[key] ?: return ModelHealthState.AVAILABLE // 미등록 모델은 사용 가능으로 본다
        val live = refreshLocked(r, now)
        live.state
    }

    /** 등록되지 않은 모델은 사용 가능으로 본다 */
    fun isAvailable(key: String, now: Long = clock()): Boolean = stateOf(key, now) == ModelHealthState.AVAILABLE

    fun isBlocked(key: String, now: Long = clock()): Boolean = !isAvailable(key, now)

    /** 실측 2500ms 초과로 느린 모델인가 */
    fun isSlow(key: String, now: Long = clock()): Boolean = synchronized(lock) {
        val r = records[key] ?: return false
        r.samples > 0 && r.avgLatencyMs > SLOW_LATENCY_MS
    }

    // ─────────── 상태 전이 (0ms 즉시 기록) ───────────

    /** 응답 성공 — EMA 갱신 + 즉시 AVAILABLE */
    fun onSuccess(key: String, latencyMs: Long, now: Long = clock()): ModelHealthRecord = synchronized(lock) {
        val cur = records[key] ?: ModelHealthRecord(key = key).also { records[key] = it }
        val ms = latencyMs.coerceAtLeast(0L)
        val ema = if (cur.samples == 0) ms else (cur.avgLatencyMs * 3 + ms) / 4
        val r = cur.copy(
            state = ModelHealthState.AVAILABLE, untilMs = 0L, reason = "",
            avgLatencyMs = ema, samples = (cur.samples + 1).coerceAtMost(9999),
            ok = cur.ok + 1, lastType = null, rev = ++revSeq,
        )
        records[key] = r
        push(r)
        r
    }

    /** 429/한도 — 지금 즉시 쿨다운(0ms 기록). [retryAfterSec] 가 있으면 그 값을, 없으면 짧은 기본값을 쓴다. 반환: untilMs */
    fun onRateLimit(key: String, retryAfterSec: Long? = null, daily: Boolean = false, now: Long = clock()): Long {
        val cd = if (daily) {
            val byRetry = retryAfterSec?.let { it * 1000L }
            val byReset = untilNextDailyReset(now)
            (byRetry ?: byReset).coerceIn(DAILY_LIMIT_MIN_COOLDOWN_MS, DAILY_LIMIT_MAX_COOLDOWN_MS)
        } else {
            (retryAfterSec?.let { it * 1000L } ?: RATE_LIMIT_DEFAULT_COOLDOWN_MS)
                .coerceIn(RATE_LIMIT_MIN_COOLDOWN_MS, RATE_LIMIT_MAX_COOLDOWN_MS)
        }
        return cooldownLocked(
            key, now + cd, if (daily) ErrType.DAILY_LIMIT else ErrType.RATE_LIMIT,
            if (daily) "일 한도" else "요청 한도", now,
        ).untilMs
    }

    /** 실패 종류에 따른 상태 전이 — 한도는 COOLDOWN, 404·인증·키 없음은 DISABLED, 그 외는 짧은 COOLDOWN */
    fun onFailure(
        key: String,
        type: ErrType,
        cooldownMs: Long = 0L,
        retryAfterSec: Long? = null,
        now: Long = clock(),
    ): ModelHealthRecord = synchronized(lock) {
        when (type) {
            ErrType.RATE_LIMIT -> {
                onRateLimit(key, retryAfterSec, daily = false, now = now)
                records[key]!!
            }
            ErrType.DAILY_LIMIT -> {
                onRateLimit(key, retryAfterSec, daily = true, now = now)
                records[key]!!
            }
            ErrType.NOT_FOUND -> disableLocked(key, "없는 모델(404)", type, now)
            ErrType.AUTH -> disableLocked(key, "인증·권한 오류", type, now)
            ErrType.NO_KEY -> disableLocked(key, "API 키 없음", type, now)
            else -> cooldownLocked(
                key, now + cooldownMs.coerceAtLeast(1_000L), type,
                when (type) {
                    ErrType.NETWORK -> "응답 지연·연결 끊김"
                    ErrType.SERVER -> "서버 오류"
                    ErrType.BAD_REQUEST -> "요청 형식 오류"
                    ErrType.EMPTY -> "빈 응답"
                    ErrType.BLOCKED -> "안전 필터"
                    else -> "일시 오류"
                },
                now,
            )
        }
    }

    private fun cooldownLocked(key: String, untilMs: Long, type: ErrType, reason: String, now: Long): ModelHealthRecord {
        val cur = records[key] ?: ModelHealthRecord(key = key)
        val r = cur.copy(
            state = ModelHealthState.COOLDOWN, untilMs = untilMs, reason = reason,
            fail = cur.fail + 1, lastType = type, rev = ++revSeq,
        )
        records[key] = r
        return r
    }

    private fun disableLocked(key: String, reason: String, type: ErrType?, now: Long): ModelHealthRecord {
        val cur = records[key] ?: ModelHealthRecord(key = key)
        val r = cur.copy(
            state = ModelHealthState.DISABLED, untilMs = 0L, reason = reason,
            fail = cur.fail + 1, lastType = type, rev = ++revSeq,
        )
        records[key] = r
        return r
    }

    /** 만료된 COOLDOWN 을 AVAILABLE 로 되돌린다 (lazy, O(1)) */
    private fun refreshLocked(r: ModelHealthRecord, now: Long): ModelHealthRecord {
        if (r.state == ModelHealthState.COOLDOWN && now >= r.untilMs) {
            val back = r.copy(state = ModelHealthState.AVAILABLE, untilMs = 0L, reason = "", lastType = null, rev = ++revSeq)
            records[r.key] = back
            push(back)
            return back
        }
        return r
    }

    private fun push(r: ModelHealthRecord) {
        val q = buckets.getOrPut(r.role) { PriorityQueue() }
        q.add(Entry(r.key, r.rev, scoreOf(r)))
        // 1.0.123 — 오래된 rev 항목이 쌓이면 버킷을 압축 (드물게만 일어나는 O(n log n) 정리 — 평소 선택은 O(1))
        if (q.size > records.size * 4 + 64) {
            q.clear()
            for (rec in records.values) {
                if (rec.role == r.role && rec.state == ModelHealthState.AVAILABLE) q.add(Entry(rec.key, rec.rev, scoreOf(rec)))
            }
        }
    }

    /** 낮을수록 우선: 실측 ≤1000ms(점수 ~≤1000) → 측정 전(1400) → 실측 ≤2500ms → 실측 >2500ms(+10000 강등) */
    private fun scoreOf(r: ModelHealthRecord): Long {
        val lat = if (r.samples > 0) r.avgLatencyMs else DEFAULT_LATENCY_MS
        val slowPenalty = if (r.samples > 0 && r.avgLatencyMs > SLOW_LATENCY_MS) SLOW_PENALTY_MS else 0L
        val prio = r.priority.coerceIn(0, MAX_PRIORITY_MS).toLong() * PRIORITY_WEIGHT_MS
        return lat + slowPenalty + prio
    }

    // ─────────── 즉시 선택 (O(1) 버킷) ───────────

    /**
     * 지금 바로 쓸 수 있는 최우선 모델 key 를 역할 버킷에서 즉시 고른다.
     *  - 같은 역할의 AVAILABLE 이 없으면 [ROLE_FALLBACK] 순서로 다른 역할의 AVAILABLE 을 본다.
     *  - 실측 응답속도 ≤ [LATENCY_TARGET_MS] 빠른 모델이 항상 먼저, > [SLOW_LATENCY_MS] 느린 모델은 다른 AVAILABLE 이 없을 때만.
     *  - COOLDOWN/DISABLED 는 네트워크 호출 없이 O(1) 로 건너뛴다 (만료된 COOLDOWN 은 이때 자동 복귀).
     */
    fun pick(role: ModelRole, exclude: Set<String> = emptySet(), now: Long = clock()): String? = synchronized(lock) {
        val order = ROLE_FALLBACK[role] ?: listOf(role)
        for (r in order) {
            bestInBucketLocked(r, exclude, now)?.let { return it }
        }
        null
    }

    private fun bestInBucketLocked(role: ModelRole, exclude: Set<String>, now: Long): String? {
        val q = buckets[role] ?: return null
        val held = ArrayList<Entry>()
        try {
            while (true) {
                val e = q.peek() ?: return null
                val rec = records[e.key]
                if (rec == null || e.rev != rec.rev) {
                    q.poll()
                    continue
                }
                if (rec.state == ModelHealthState.COOLDOWN && now >= rec.untilMs) {
                    q.poll()
                    // refreshLocked 이 새 항목(새 rev)을 push 했으므로 이 항목은 버린다
                    refreshLocked(rec, now)
                    continue
                }
                if (rec.state != ModelHealthState.AVAILABLE) {
                    q.poll()
                    continue
                }
                if (e.key in exclude) {
                    q.poll()
                    held += e
                    continue
                }
                return e.key
            }
        } finally {
            for (h in held) q.add(h)
        }
    }

    // ─────────── 목록 정렬 (실측 1000ms 목표 · 2500ms 느린 모델 강등) ───────────

    /**
     * 후보 목록을 건강 상태·실측 응답속도 기준으로 안정 정렬한다 (같은 등급 안에서는 원래 역할 순서 유지).
     *  0 = AVAILABLE · 실측 ≤ [targetMs] (빠른 모델 최우선)
     *  1 = AVAILABLE · 측정 전
     *  2 = AVAILABLE · 실측 ≤ [SLOW_LATENCY_MS]
     *  3 = AVAILABLE · 실측 > [SLOW_LATENCY_MS] (느린 모델 강등 — 다른 빠른 후보가 없을 때만)
     *  4 = COOLDOWN / 5 = DISABLED
     */
    fun <T> orderForTarget(
        items: List<T>,
        keyOf: (T) -> String,
        now: Long = clock(),
        targetMs: Long = LATENCY_TARGET_MS,
    ): List<T> {
        if (items.size <= 1) return items
        synchronized(lock) {
            return items.sortedWith(compareBy<T> { rankLocked(keyOf(it), now, targetMs) })
        }
    }

    /** 같은 정렬 기준의 순위 (낮을수록 우선) */
    fun rankOf(key: String, now: Long = clock(), targetMs: Long = LATENCY_TARGET_MS): Int = synchronized(lock) {
        rankLocked(key, now, targetMs)
    }

    private fun rankLocked(key: String, now: Long, targetMs: Long): Int {
        val raw = records[key] ?: return 1
        val r = refreshLocked(raw, now)
        return when (r.state) {
            ModelHealthState.DISABLED -> 5
            ModelHealthState.COOLDOWN -> 4
            ModelHealthState.AVAILABLE -> when {
                r.samples > 0 && r.avgLatencyMs <= targetMs -> 0
                r.samples == 0 -> 1
                r.avgLatencyMs <= SLOW_LATENCY_MS -> 2
                else -> 3
            }
        }
    }

    // ─────────── 대기 판단 · 요약 ───────────

    /** 지금 AVAILABLE 인 모델이 하나라도 있는가 (만료 반영) */
    fun hasAvailable(now: Long = clock()): Boolean = synchronized(lock) {
        records.values.any { refreshLocked(it, now).state == ModelHealthState.AVAILABLE }
    }

    /** 가장 빨리 풀리는 COOLDOWN 의 untilMs — 없으면 null */
    fun soonestCooldownUntil(now: Long = clock()): Long? = synchronized(lock) {
        var best: Long? = null
        for (r0 in records.values.toList()) {
            val r = refreshLocked(r0, now)
            if (r.state == ModelHealthState.COOLDOWN && (best == null || r.untilMs < best)) best = r.untilMs
        }
        best
    }

    /** 지금 쿨다운 중인 모델 key 들 (만료 반영) */
    fun coolingKeys(now: Long = clock()): Set<String> = synchronized(lock) {
        val out = HashSet<String>()
        for (r0 in records.values.toList()) {
            val r = refreshLocked(r0, now)
            if (r.state == ModelHealthState.COOLDOWN) out += r.key
        }
        out
    }

    /** 한도(429/일 한도)로 쿨다운 중인 모델 key 들 */
    fun rateLimitedKeys(now: Long = clock()): Set<String> = synchronized(lock) {
        val out = HashSet<String>()
        for (r0 in records.values.toList()) {
            val r = refreshLocked(r0, now)
            if (r.state == ModelHealthState.COOLDOWN && (r.lastType == ErrType.RATE_LIMIT || r.lastType == ErrType.DAILY_LIMIT)) out += r.key
        }
        out
    }

    /** 영구 제외(DISABLED) 된 모델 key 들 */
    fun disabledKeys(now: Long = clock()): Set<String> = synchronized(lock) {
        val out = HashSet<String>()
        for (r0 in records.values.toList()) {
            val r = refreshLocked(r0, now)
            if (r.state == ModelHealthState.DISABLED) out += r.key
        }
        out
    }

    /** 가능/대기/제외 개수 (만료 반영) */
    fun counts(now: Long = clock()): HealthCounts = synchronized(lock) {
        var a = 0
        var c = 0
        var d = 0
        for (r0 in records.values.toList()) {
            when (refreshLocked(r0, now).state) {
                ModelHealthState.AVAILABLE -> a++
                ModelHealthState.COOLDOWN -> c++
                ModelHealthState.DISABLED -> d++
            }
        }
        HealthCounts(a, c, d)
    }

    /** DiagnosticLog 한 줄 요약 — `모델 건강: 가능 A / 대기 C / 제외 D` */
    fun summary(now: Long = clock()): String {
        val c = counts(now)
        return "모델 건강: 가능 ${c.available} / 대기 ${c.cooldown} / 제외 ${c.disabled}"
    }

    // ─────────── 초기화 · 설정 변경 ───────────

    /** 모든 COOLDOWN 해제 (사용자가 모델 화면에서 '초기화') */
    fun resetCooldowns(now: Long = clock()): Int = synchronized(lock) {
        var n = 0
        for (r in records.values.toList()) {
            if (r.state == ModelHealthState.COOLDOWN) {
                val back = r.copy(state = ModelHealthState.AVAILABLE, untilMs = 0L, reason = "", lastType = null, rev = ++revSeq)
                records[r.key] = back
                push(back)
                n++
            }
        }
        n
    }

    /** 특정 오류(예: NETWORK)로 인한 COOLDOWN 만 해제 (인터넷 복귀 시) */
    fun forgive(type: ErrType, now: Long = clock()): Int = synchronized(lock) {
        var n = 0
        for (r in records.values.toList()) {
            if (r.state == ModelHealthState.COOLDOWN && r.lastType == type) {
                val back = r.copy(state = ModelHealthState.AVAILABLE, untilMs = 0L, reason = "", lastType = null, rev = ++revSeq)
                records[r.key] = back
                push(back)
                n++
            }
        }
        n
    }

    /**
     * API 키·모델 목록이 바뀌었을 때 — DISABLED 를 전부 다시 AVAILABLE 로 되살린다 (그때까지 영구 제외된 모델 재검토).
     */
    fun onConfigChanged(now: Long = clock()): Int = synchronized(lock) {
        var n = 0
        for (r in records.values.toList()) {
            if (r.state == ModelHealthState.DISABLED) {
                val back = r.copy(state = ModelHealthState.AVAILABLE, untilMs = 0L, reason = "", lastType = null, rev = ++revSeq)
                records[r.key] = back
                push(back)
                n++
            }
        }
        n
    }

    /** 전부 초기화 (테스트·로그아웃용) */
    fun clear() = synchronized(lock) {
        records.clear()
        buckets.clear()
        revSeq = 0L
    }

    /**
     * 1.0.126 — 사용자가 꺼졌던 모델 스위치를 다시 켜면 그 모델의 상태·사유·실패 카운트를 초기화한다.
     */
    fun resetModel(key: String, now: Long = clock()): Boolean = synchronized(lock) {
        val cur = records[key] ?: return false
        val back = cur.copy(
            state = ModelHealthState.AVAILABLE, untilMs = 0L, reason = "", lastType = null,
            avgLatencyMs = 0L, samples = 0, ok = 0, fail = 0, rev = ++revSeq,
        )
        records[key] = back
        push(back)
        true
    }
}
