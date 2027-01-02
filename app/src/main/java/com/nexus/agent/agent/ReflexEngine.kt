package com.nexus.agent.agent

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * NOX 1.0.124 — `System 1` 로컬 반사신경 엔진 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 * 사용자 요청: 클라우드 왕복(80~300ms+) 없이 **MediaProjection 프레임이 들어오는 즉시 로컬에서 5~30ms 안에
 * 클릭/스와이프를 실행**한다.
 *
 *  - [ReflexRule] 최대 [MAX_RULES](16)개 동시 등록.
 *  - 트리거 [ReflexTrigger]:
 *      · [ReflexTrigger.RegionDiff]  — 지정 정규화 영역(x1,y1,x2,y2)의 픽셀 변화율(MAD %) >= thresholdPct
 *      · [ReflexTrigger.RegionColor] — 지정 영역 평균 RGB 와 목표 색의 유클리드 거리 <= tolerance 로
 *                                          **이전 프레임은 범위 밖 → 이번 프레임 안** 으로 들어올 때(edge trigger)
 *      · [ReflexTrigger.OcrText]     — 최신 [OCR] 줄에 키워드 포함
 *  - 액션 [ReflexAction]: TAP(x, y) / SWIPE(x1, y1, x2, y2, durationMs) — 좌표는 0~1 정규화.
 *  - [ReflexRule.oneShot] (기본 true), [ReflexRule.cooldownMs] (기본 80ms), `enabled`, `expiresAtMs`(기본 5분 안전 만료).
 *  - [onFrame] 은 OCR·저장보다 먼저 최우선 0ms 경로로 호출된다 — 규칙 평가는 그리드 셀 순회만 하므로 1ms 미만.
 *  - 매치되면 [executor] 로 즉시 실행을 넘기고, 작업 종료·사용자 정지 시 [safeStop] 으로 안전하게 정리한다.
 */
enum class ReflexTriggerType(val ko: String) {
    REGION_DIFF("영역 변화"),
    REGION_COLOR("영역 색 진입"),
    OCR_TEXT("OCR 문구"),
}

enum class ReflexActionType(val ko: String) {
    TAP("탭"),
    SWIPE("스와이프"),
}

sealed class ReflexTrigger {
    abstract val type: ReflexTriggerType

    /** 지정 정규화 영역의 픽셀 변화율 >= thresholdPct */
    data class RegionDiff(
        val x1: Float = 0f, val y1: Float = 0f, val x2: Float = 1f, val y2: Float = 1f,
        val thresholdPct: Float = ReflexEngine.DEFAULT_THRESHOLD_PCT,
    ) : ReflexTrigger() {
        override val type: ReflexTriggerType get() = ReflexTriggerType.REGION_DIFF
    }

    /** 지정 영역 평균 RGB 가 목표 색에 tolerance 이내로 '새로 진입' 할 때 (edge trigger) */
    data class RegionColor(
        val x1: Float = 0f, val y1: Float = 0f, val x2: Float = 1f, val y2: Float = 1f,
        val r: Int = 0, val g: Int = 0, val b: Int = 0,
        val tolerance: Float = ReflexEngine.DEFAULT_TOLERANCE,
    ) : ReflexTrigger() {
        override val type: ReflexTriggerType get() = ReflexTriggerType.REGION_COLOR
    }

    /** 최신 OCR 줄에 keyword 포함 */
    data class OcrText(val keyword: String) : ReflexTrigger() {
        override val type: ReflexTriggerType get() = ReflexTriggerType.OCR_TEXT
    }
}

/** 반사 액션 — 좌표는 모두 0~1 정규화 (실행 시 화면 픽셀 크기로 환산) */
data class ReflexAction(
    val type: ReflexActionType = ReflexActionType.TAP,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val x2: Float = 0.5f,
    val y2: Float = 0.5f,
    val durationMs: Long = ReflexEngine.TAP_DURATION_MS,
)

data class ReflexRule(
    val id: String = "",
    val name: String,
    val trigger: ReflexTrigger,
    val action: ReflexAction,
    val oneShot: Boolean = true,
    val cooldownMs: Long = ReflexEngine.DEFAULT_COOLDOWN_MS,
    val enabled: Boolean = true,
    val createdAtMs: Long = 0L,
    /** 절대 시각(epoch ms) — 0 이면 등록 시점 + [ReflexEngine.DEFAULT_TTL_MS](5분) */
    val expiresAtMs: Long = 0L,
) {
    val triggerType: ReflexTriggerType get() = trigger.type
}

/** 규칙이 매치되어 실행 대기열에 들어간 1건 */
data class ReflexFire(val rule: ReflexRule, val action: ReflexAction, val firedAtMs: Long)

/** 등록 결과 — 성공하면 [rule] 과 `id` 가 들어간 [message] */
data class ReflexRegisterResult(val ok: Boolean, val rule: ReflexRule? = null, val message: String)

object ReflexEngine {

    /** 동시에 둘 수 있는 최대 규칙 수 */
    const val MAX_RULES = 16

    /** 기본 쿨다운 (같은 규칙이 연달아 울리지 않게) */
    const val DEFAULT_COOLDOWN_MS = 80L
    const val MIN_COOLDOWN_MS = 0L
    const val MAX_COOLDOWN_MS = 10_000L

    /** 안전 만료 기본값 — 5분 */
    const val DEFAULT_TTL_MS = 5 * 60_000L
    const val MAX_TTL_MS = 60 * 60_000L
    const val DEFAULT_EXPIRES_IN_SEC = 300

    const val TAP_DURATION_MS = 20L
    const val SWIPE_DURATION_MS = 300L
    const val MIN_SWIPE_MS = 50L
    const val MAX_DURATION_MS = 3_000L

    /** REGION_DIFF 기본 변화율 임계값 (%) */
    const val DEFAULT_THRESHOLD_PCT = 10f
    /** REGION_COLOR 기본 색 허용 거리 (RGB 유클리드) */
    const val DEFAULT_TOLERANCE = 30f
    const val MAX_TOLERANCE = 442f

    /** 규칙 이름 최대 글자 수 */
    const val MAX_NAME_CHARS = 40

    @Volatile
    var clock: () -> Long = { System.currentTimeMillis() }

    /** 실행기 — ScreenCaptureStream 이 접근성 서비스로 탭·스와이프를 보내도록 설치한다 */
    @Volatile
    var executor: ((ReflexFire) -> Unit)? = null

    private val rules = ArrayList<ReflexRule>()
    private val lastFiredAtMs = HashMap<String, Long>()
    private var prevGrid: IntArray? = null
    private var prevW: Int = 0
    private var prevH: Int = 0
    private var idCounter: Long = 0L
    private var fireCounter: Long = 0L
    private var completedOneShots: Long = 0L

    // ─────────── 등록 · 조회 · 해제 ───────────

    /**
     * 규칙을 등록한다. 최대 [MAX_RULES]개를 넘으면 실패 결과를 돌려준다.
     *  - `id` 가 비어 있으면 `rfx_N` 을 새로 발급한다.
     *  - `expiresAtMs` 가 0 이면 [nowMs] + [DEFAULT_TTL_MS] 로 안전 만료를 건다.
     */
    @Synchronized
    fun register(rule: ReflexRule, nowMs: Long = clock()): ReflexRegisterResult {
        pruneExpiredLocked(nowMs)
        val name = rule.name.trim().replace(Regex("\\s+"), " ").take(MAX_NAME_CHARS).ifBlank { "반사 규칙" }
        val trigger = normalizeTrigger(rule.trigger)
            ?: return ReflexRegisterResult(false, null, "반사 규칙 트리거가 올바르지 않아요: REGION_DIFF · REGION_COLOR · OCR_TEXT 중 하나와 올바른 영역·키워드가 필요합니다.")
        val action = normalizeAction(rule.action)
        if (rules.size >= MAX_RULES) {
            return ReflexRegisterResult(false, null, "반사 규칙은 최대 ${MAX_RULES}개까지 동시에 둘 수 있어요. clear_reflex_rules 로 정리한 뒤 다시 등록하세요.")
        }
        val id = rule.id.trim().take(24).takeIf { it.isNotEmpty() && rules.none { r -> r.id == it } }
            ?: "rfx_${++idCounter}"
        val created = rule.createdAtMs.takeIf { it > 0L } ?: nowMs
        val expires = if (rule.expiresAtMs > 0L) rule.expiresAtMs.coerceIn(nowMs + 1L, nowMs + MAX_TTL_MS) else nowMs + DEFAULT_TTL_MS
        val stored = ReflexRule(
            id = id,
            name = name,
            trigger = trigger,
            action = action,
            oneShot = rule.oneShot,
            cooldownMs = rule.cooldownMs.coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS),
            enabled = rule.enabled,
            createdAtMs = created,
            expiresAtMs = expires,
        )
        rules += stored
        lastFiredAtMs.remove(id)
        val ttlSec = ((expires - nowMs).coerceAtLeast(0L) / 1000L).coerceAtLeast(1L)
        return ReflexRegisterResult(
            ok = true,
            rule = stored,
            message = "반사 규칙 등록 완료: id=${stored.id} · ${stored.name} · ${stored.triggerType.name}(${stored.triggerType.ko}) · ${action.type.name}(${action.type.ko}) · " +
                "${if (stored.oneShot) "1회" else "반복"} · 쿨다운 ${stored.cooldownMs}ms · 만료까지 ${ttlSec}초",
        )
    }

    /** [register] 편의 — 성공하면 등록된 규칙(발급된 id 포함), 실패하면 null */
    @Synchronized
    fun add(rule: ReflexRule, nowMs: Long = clock()): ReflexRule? = register(rule, nowMs).rule

    /** 활성(미만료 · enabled) 규칙 목록 */
    @Synchronized
    fun list(nowMs: Long = clock()): List<ReflexRule> {
        pruneExpiredLocked(nowMs)
        return rules.filter { it.enabled }.toList()
    }

    /** 지금 등록된 규칙 수 (만료 정리 후) */
    @Synchronized
    fun size(nowMs: Long = clock()): Int {
        pruneExpiredLocked(nowMs)
        return rules.size
    }

    /** 활성 규칙이 하나라도 있는가 — ScreenCaptureStream 이 프레임 처리 간격을 낮출지 결정 */
    @Synchronized
    fun hasEnabledRule(nowMs: Long = clock()): Boolean {
        pruneExpiredLocked(nowMs)
        return rules.any { it.enabled }
    }

    /** 지금까지 발화한 횟수 */
    @Synchronized
    fun firedCount(): Long = fireCounter

    /** oneShot 으로 완료 정리된 규칙 수 */
    @Synchronized
    fun completedCount(): Long = completedOneShots

    /** 지정 id 규칙 하나 제거 */
    @Synchronized
    fun clear(id: String): Boolean {
        val key = id.trim()
        if (key.isEmpty()) return false
        val removed = rules.removeAll { it.id == key }
        if (removed) lastFiredAtMs.remove(key)
        return removed
    }

    /** 모든 규칙 제거 · 실행 상태 초기화 — 제거한 규칙 수를 돌려준다 */
    @Synchronized
    fun clearAll(): Int {
        val n = rules.size
        rules.clear()
        lastFiredAtMs.clear()
        prevGrid = null
        prevW = 0
        prevH = 0
        return n
    }

    /** 만료된 규칙을 정리하고 남은 개수를 돌려준다 */
    @Synchronized
    fun pruneExpired(nowMs: Long = clock()): Int = pruneExpiredLocked(nowMs)

    /**
     * 작업 종료 · 사용자 정지 · 화면 공유 중지 때 안전 중지한다.
     * oneShot 으로 이미 끝난 규칙은 정리되어 있고, 남은 규칙(반복 포함)도 모두 제거해 더 이상 화면을 건드리지 않는다.
     * 제거한 규칙 수를 돌려준다.
     */
    @Synchronized
    fun safeStop(): Int {
        val n = rules.size
        rules.clear()
        lastFiredAtMs.clear()
        prevGrid = null
        prevW = 0
        prevH = 0
        return n
    }

    /** 새 화면 공유 세션 시작 시 이전 프레임 기준선 제거 (오래된 프레임과 비교해 오발동하지 않게) */
    @Synchronized
    fun resetFrames() {
        prevGrid = null
        prevW = 0
        prevH = 0
    }

    // ─────────── 0ms 경로: 프레임 평가 ───────────

    /**
     * 프레임 그리드(셀별 r,g,b 3연속 — [PixelChange.gridFromArgb] 결과 · 16×16)를 받아
     * 등록된 규칙을 등록 순서대로 평가한다. 조건이 맞는 규칙은 [ReflexFire] 로 돌려주고 [executor] 를 즉시 호출한다.
     *
     *  - OCR·저장보다 먼저 호출되는 최우선 경로 — 규칙이 없으면 그리드 기준선만 갱신하고 바로 돌아간다.
     *  - REGION_DIFF · REGION_COLOR 는 직전 프레임이 있어야 판정한다(첫 프레임은 기준선).
     *  - REGION_COLOR 는 **이전 프레임 밖 → 이번 프레임 안** 으로 들어올 때만 울린다(edge trigger).
     *  - oneShot 규칙은 발화 즉시 목록에서 제거하고, 모든 규칙은 cooldownMs 안에 다시 울리지 않는다.
     */
    @Synchronized
    fun onFrame(
        grid: IntArray,
        gridW: Int = ScreenChangeStore.GRID_W,
        gridH: Int = ScreenChangeStore.GRID_H,
        ocrLines: List<String> = emptyList(),
        nowMs: Long = clock(),
    ): List<ReflexFire> {
        if (gridW <= 0 || gridH <= 0 || grid.size < gridW * gridH * 3) return emptyList()
        pruneExpiredLocked(nowMs)
        val prev = prevGrid
        val comparable = prev != null && prev.size == gridW * gridH * 3 && prevW == gridW && prevH == gridH
        if (rules.isEmpty()) {
            rememberGridLocked(grid, gridW, gridH)
            return emptyList()
        }
        val fires = ArrayList<ReflexFire>(2)
        val removeIds = ArrayList<String>(1)
        for (rule in rules) {
            if (!rule.enabled) continue
            val last = lastFiredAtMs[rule.id]
            if (last != null && nowMs - last < rule.cooldownMs) continue
            val hit: Boolean = when (val tr = rule.trigger) {
                is ReflexTrigger.OcrText -> tr.keyword.isNotBlank() && ocrLines.any { it.contains(tr.keyword, ignoreCase = true) }
                is ReflexTrigger.RegionDiff -> comparable && regionDiffPercent(prev!!, grid, gridW, gridH, tr) >= tr.thresholdPct
                is ReflexTrigger.RegionColor -> comparable && regionColorEntered(prev!!, grid, gridW, gridH, tr)
            }
            if (!hit) continue
            lastFiredAtMs[rule.id] = nowMs
            fires += ReflexFire(rule, rule.action, nowMs)
            if (rule.oneShot) removeIds += rule.id
        }
        if (removeIds.isNotEmpty()) {
            rules.removeAll { it.id in removeIds }
            removeIds.forEach { lastFiredAtMs.remove(it) }
            completedOneShots += removeIds.size
        }
        rememberGridLocked(grid, gridW, gridH)
        if (fires.isNotEmpty()) {
            fireCounter += fires.size
            val ex = executor
            if (ex != null) for (f in fires) runCatching { ex.invoke(f) }
        }
        return fires
    }

    private fun rememberGridLocked(grid: IntArray, w: Int, h: Int) {
        prevGrid = grid.copyOf()
        prevW = w
        prevH = h
    }

    private fun pruneExpiredLocked(nowMs: Long): Int {
        if (rules.isEmpty()) return 0
        val expired = rules.filter { it.expiresAtMs in 1L..nowMs }.map { it.id }
        if (expired.isEmpty()) return 0
        rules.removeAll { it.id in expired }
        expired.forEach { lastFiredAtMs.remove(it) }
        return expired.size
    }

    /** `[System 1 반사] 규칙명 트리거 → 실행 완료 (Nms)` 한 줄 — DiagnosticLog detail 에 그대로 기록한다 */
    fun logLine(ruleName: String, elapsedMs: Long): String {
        val n = ruleName.trim().replace(Regex("\\s+"), " ").take(MAX_NAME_CHARS).ifBlank { "반사 규칙" }
        return "[System 1 반사] $n 트리거 → 실행 완료 (${elapsedMs.coerceAtLeast(0L)}ms)"
    }

    // ─────────── 평가 계산 (순수 · 빠름) ───────────

    /** 정규화 영역 → 그리드 셀 범위 [cx1, cy1, cx2(exclusive), cy2(exclusive)] */
    private fun cellRange(w: Int, h: Int, x1: Float, y1: Float, x2: Float, y2: Float): IntArray {
        val cx1 = floorGrid(x1, w)
        val cy1 = floorGrid(y1, h)
        val cx2 = ceil(x2 * w).toInt().coerceIn(cx1 + 1, w)
        val cy2 = ceil(y2 * h).toInt().coerceIn(cy1 + 1, h)
        return intArrayOf(cx1, cy1, cx2, cy2)
    }

    private fun floorGrid(v: Float, cells: Int): Int =
        (v.coerceIn(0f, 1f) * cells).toInt().coerceIn(0, (cells - 1).coerceAtLeast(0))

    /** 지정 영역의 평균 절대 채널 차이(MAD)를 255 기준 백분율(0~100)로 — [ScreenChangeStore.computeFrameDiff] 와 같은 정의 */
    private fun regionDiffPercent(prev: IntArray, curr: IntArray, w: Int, h: Int, tr: ReflexTrigger.RegionDiff): Double {
        val r = cellRange(w, h, tr.x1, tr.y1, tr.x2, tr.y2)
        var sum = 0L
        var cells = 0
        for (y in r[1] until r[3]) {
            val row = y * w
            for (x in r[0] until r[2]) {
                val i = (row + x) * 3
                sum += abs(prev[i] - curr[i]) + abs(prev[i + 1] - curr[i + 1]) + abs(prev[i + 2] - curr[i + 2])
                cells++
            }
        }
        if (cells == 0) return 0.0
        return (sum.toDouble() / (cells * 3.0)) / 255.0 * 100.0
    }

    private fun averageRgb(grid: IntArray, w: Int, h: Int, tr: ReflexTrigger.RegionColor): FloatArray {
        val r = cellRange(w, h, tr.x1, tr.y1, tr.x2, tr.y2)
        var sr = 0L
        var sg = 0L
        var sb = 0L
        var n = 0
        for (y in r[1] until r[3]) {
            val row = y * w
            for (x in r[0] until r[2]) {
                val i = (row + x) * 3
                sr += grid[i]; sg += grid[i + 1]; sb += grid[i + 2]
                n++
            }
        }
        if (n == 0) return floatArrayOf(0f, 0f, 0f)
        return floatArrayOf(sr.toFloat() / n, sg.toFloat() / n, sb.toFloat() / n)
    }

    private fun colorDistance(avg: FloatArray, tr: ReflexTrigger.RegionColor): Float {
        val dr = avg[0] - tr.r
        val dg = avg[1] - tr.g
        val db = avg[2] - tr.b
        return sqrt(dr * dr + dg * dg + db * db)
    }

    /** 이전 프레임은 목표 색 범위 밖 → 이번 프레임은 범위 안 (edge trigger) */
    private fun regionColorEntered(prev: IntArray, curr: IntArray, w: Int, h: Int, tr: ReflexTrigger.RegionColor): Boolean {
        val nowInside = colorDistance(averageRgb(curr, w, h, tr), tr) <= tr.tolerance
        if (!nowInside) return false
        val wasInside = colorDistance(averageRgb(prev, w, h, tr), tr) <= tr.tolerance
        return !wasInside
    }

    // ─────────── 정규화 · 검증 ───────────

    private fun clamp01(v: Float): Float = if (v.isNaN()) 0f else v.coerceIn(0f, 1f)

    private fun normalizeTrigger(tr: ReflexTrigger): ReflexTrigger? = when (tr) {
        is ReflexTrigger.OcrText -> {
            val k = tr.keyword.trim().take(60)
            if (k.isEmpty()) null else ReflexTrigger.OcrText(k)
        }
        is ReflexTrigger.RegionDiff -> {
            val r = normalizeRect(tr.x1, tr.y1, tr.x2, tr.y2) ?: return null
            ReflexTrigger.RegionDiff(r[0], r[1], r[2], r[3], tr.thresholdPct.coerceIn(0.01f, 100f))
        }
        is ReflexTrigger.RegionColor -> {
            val r = normalizeRect(tr.x1, tr.y1, tr.x2, tr.y2) ?: return null
            ReflexTrigger.RegionColor(
                r[0], r[1], r[2], r[3],
                r = tr.r.coerceIn(0, 255), g = tr.g.coerceIn(0, 255), b = tr.b.coerceIn(0, 255),
                tolerance = tr.tolerance.coerceIn(0f, MAX_TOLERANCE),
            )
        }
    }

    private fun normalizeRect(x1: Float, y1: Float, x2: Float, y2: Float): FloatArray? {
        var a = clamp01(x1)
        var b = clamp01(y1)
        var c = clamp01(x2)
        var d = clamp01(y2)
        if (c < a) { val t = a; a = c; c = t }
        if (d < b) { val t = b; b = d; d = t }
        if (c - a < 0.001f || d - b < 0.001f) return null
        return floatArrayOf(a, b, c, d)
    }

    private fun normalizeAction(a: ReflexAction): ReflexAction {
        val x = clamp01(a.x); val y = clamp01(a.y)
        return when (a.type) {
            ReflexActionType.TAP -> ReflexAction(
                type = ReflexActionType.TAP, x = x, y = y, x2 = x, y2 = y,
                durationMs = if (a.durationMs <= 0L) TAP_DURATION_MS else a.durationMs.coerceIn(10L, 2_000L),
            )
            ReflexActionType.SWIPE -> ReflexAction(
                type = ReflexActionType.SWIPE, x = x, y = y, x2 = clamp01(a.x2), y2 = clamp01(a.y2),
                durationMs = if (a.durationMs <= 0L) SWIPE_DURATION_MS else a.durationMs.coerceIn(MIN_SWIPE_MS, MAX_DURATION_MS),
            )
        }
    }

    // ─────────── AI 도구 인자(JSON) 파싱 ───────────

    /**
     * `set_reflex_rule` 도구 인자를 [ReflexRule] 로 해석해 등록한다.
     * 허용 형식(유연):
     * ```
     * {"name":"빨간 버튼 감지","trigger":"REGION_COLOR","region":[0.4,0.8,0.6,0.95],
     *  "r":255,"g":0,"b":0,"tolerance":40,
     *  "action":"tap","x":0.5,"y":0.88,
     *  "oneShot":true,"cooldownMs":80,"expiresInSec":300}
     * ```
     * `trigger` 는 문자열 또는 `{"type":"REGION_DIFF","region":[...],"thresholdPct":8}` 객체 모두 받는다.
     */
    fun registerFromArgs(args: JSONObject, nowMs: Long = clock()): ReflexRegisterResult {
        val trigNested = args.opt("trigger") as? JSONObject
        val src = trigNested ?: args
        val rawType = if (trigNested != null) trigNested.optString("type", trigNested.optString("trigger", ""))
        else args.optString("trigger", args.optString("triggerType", args.optString("trigger_type", args.optString("type", ""))))
        val typeStr = rawType.trim().uppercase().replace('-', '_').replace(' ', '_')
        val trigger: ReflexTrigger? = when {
            typeStr.contains("DIFF") || typeStr == "변화" || typeStr == "REGIONCHANGE" -> {
                val rect = parseRect(src, args) ?: return ReflexRegisterResult(false, null, "REGION_DIFF 에는 region [x1,y1,x2,y2] (0~1 정규화)가 필요해요.")
                ReflexTrigger.RegionDiff(
                    rect[0], rect[1], rect[2], rect[3],
                    thresholdPct = optFloat(src, "thresholdPct", "threshold", "diffPct", "pct")
                        ?: optFloat(args, "thresholdPct", "threshold", "diffPct", "pct")
                        ?: DEFAULT_THRESHOLD_PCT,
                )
            }
            typeStr.contains("COLOR") || typeStr.contains("COLOUR") || typeStr == "색" -> {
                val rect = parseRect(src, args) ?: return ReflexRegisterResult(false, null, "REGION_COLOR 에는 region [x1,y1,x2,y2] (0~1 정규화)가 필요해요.")
                val rgb = parseColor(src, args) ?: return ReflexRegisterResult(false, null, "REGION_COLOR 에는 목표 색 r·g·b (0~255) 또는 color(\"#RRGGBB\")가 필요해요.")
                ReflexTrigger.RegionColor(
                    rect[0], rect[1], rect[2], rect[3], rgb[0], rgb[1], rgb[2],
                    tolerance = optFloat(src, "tolerance", "tol", "distance") ?: optFloat(args, "tolerance", "tol", "distance") ?: DEFAULT_TOLERANCE,
                )
            }
            typeStr.contains("OCR") || typeStr.contains("TEXT") || typeStr == "문구" -> {
                val k = optString(src, "keyword", "text", "query", "match").ifBlank { optString(args, "keyword", "text", "query", "match") }
                if (k.isBlank()) return ReflexRegisterResult(false, null, "OCR_TEXT 에는 keyword 가 필요해요.")
                ReflexTrigger.OcrText(k)
            }
            else -> null
        }
        if (trigger == null) {
            return ReflexRegisterResult(false, null, "trigger 종류가 필요해요: REGION_DIFF · REGION_COLOR · OCR_TEXT")
        }
        val actionNested = args.opt("action") as? JSONObject
        val actTypeRaw = when {
            actionNested != null -> actionNested.optString("type", actionNested.optString("action", "tap"))
            else -> args.optString("action", "")
        }.trim().uppercase()
        val hasEnd = hasAny(src, "x2", "y2", "toX", "toY", "endX", "endY") || hasAny(args, "x2", "y2", "toX", "toY", "endX", "endY")
        val actType = when {
            actTypeRaw.contains("SWIPE") || actTypeRaw.contains("DRAG") || actTypeRaw == "스와이프" -> ReflexActionType.SWIPE
            actTypeRaw.contains("TAP") || actTypeRaw.contains("CLICK") || actTypeRaw.contains("TOUCH") || actTypeRaw == "탭" -> ReflexActionType.TAP
            actTypeRaw.isBlank() && hasEnd -> ReflexActionType.SWIPE
            else -> ReflexActionType.TAP
        }
        val asrc = actionNested ?: args
        val x = optFloat(asrc, "x", "x1", "startX") ?: optFloat(args, "x", "x1", "startX") ?: 0.5f
        val y = optFloat(asrc, "y", "y1", "startY") ?: optFloat(args, "y", "y1", "startY") ?: 0.5f
        val x2 = optFloat(asrc, "x2", "toX", "endX") ?: optFloat(args, "x2", "toX", "endX") ?: x
        val y2 = optFloat(asrc, "y2", "toY", "endY") ?: optFloat(args, "y2", "toY", "endY") ?: y
        val durRaw = optFloat(asrc, "durationMs", "duration", "ms") ?: optFloat(args, "durationMs", "duration", "ms")
        val duration = durRaw?.toLong() ?: when (actType) {
            ReflexActionType.TAP -> TAP_DURATION_MS
            ReflexActionType.SWIPE -> SWIPE_DURATION_MS
        }
        val action = ReflexAction(actType, x, y, x2, y2, duration)
        val name = args.optString("name", args.optString("label", "")).trim().ifBlank { "반사 규칙" }
        val oneShot = optBool(args, "oneShot", "once") ?: true
        val cooldown = (optFloat(args, "cooldownMs", "cooldown")?.toLong() ?: DEFAULT_COOLDOWN_MS)
        val expiresInSec = optFloat(args, "expiresInSec", "expiresSec", "ttlSec", "ttl")
        val expiresAtAbs = optFloat(args, "expiresAtMs", "expiresAt")?.toLong() ?: 0L
        val now = if (nowMs > 0L) nowMs else clock()
        val expiresAt = when {
            expiresAtAbs > 0L -> expiresAtAbs
            expiresInSec != null -> now + (expiresInSec.toLong().coerceIn(1L, MAX_TTL_MS / 1000L) * 1000L)
            else -> now + DEFAULT_TTL_MS
        }
        val rule = ReflexRule(
            id = "", name = name, trigger = trigger, action = action,
            oneShot = oneShot, cooldownMs = cooldown, enabled = optBool(args, "enabled") ?: true,
            createdAtMs = now, expiresAtMs = expiresAt,
        )
        return register(rule, now)
    }

    /** `clear_reflex_rules` 인자 해석 — `id`(또는 `rule_id`·`name`)가 비면 전체 해제 */
    fun clearFromArgs(args: JSONObject): Pair<Boolean, String> {
        val id = args.optString("id", args.optString("rule_id", args.optString("name", ""))).trim()
        if (id.isBlank() || id.equals("all", true) || id == "전체") {
            val n = clearAll()
            return true to if (n > 0) "반사 규칙 ${n}개 전체 해제 완료" else "해제할 반사 규칙이 없어요."
        }
        val ok = clear(id)
        return if (ok) true to "반사 규칙 해제 완료: id=$id" else false to "해당 id의 반사 규칙이 없어요: $id (list_reflex_rules 로 확인)"
    }

    /** 활성 규칙을 사람이 읽는 목록 텍스트로 — `list_reflex_rules` 도구 반환값 */
    @Synchronized
    fun listText(nowMs: Long = clock()): String {
        pruneExpiredLocked(nowMs)
        val active = rules.filter { it.enabled }
        if (active.isEmpty()) return "활성 반사 규칙 없음 (등록 가능: 최대 ${MAX_RULES}개)"
        val head = "활성 반사 규칙 ${active.size}개 / 최대 ${MAX_RULES}개"
        val body = active.joinToString("\n") { r ->
            val ttlSec = ((r.expiresAtMs - nowMs).coerceAtLeast(0L) / 1000L)
            val trig = when (val t = r.trigger) {
                is ReflexTrigger.RegionDiff -> "REGION_DIFF(region=[%.3f,%.3f,%.3f,%.3f], %.1f%%)".format(t.x1, t.y1, t.x2, t.y2, t.thresholdPct)
                is ReflexTrigger.RegionColor -> "REGION_COLOR(region=[%.3f,%.3f,%.3f,%.3f], rgb=(%d,%d,%d), tol=%.0f)".format(t.x1, t.y1, t.x2, t.y2, t.r, t.g, t.b, t.tolerance)
                is ReflexTrigger.OcrText -> "OCR_TEXT(keyword=\"${t.keyword}\")"
            }
            val act = when (r.action.type) {
                ReflexActionType.TAP -> "TAP(%.3f,%.3f)".format(r.action.x, r.action.y)
                ReflexActionType.SWIPE -> "SWIPE(%.3f,%.3f→%.3f,%.3f, %dms)".format(r.action.x, r.action.y, r.action.x2, r.action.y2, r.action.durationMs)
            }
            "- id=${r.id} · ${r.name} · $trig · $act · ${if (r.oneShot) "1회" else "반복"} · 쿨다운 ${r.cooldownMs}ms · 남은 ${ttlSec}초"
        }
        return head + "\n" + body
    }

    // ── JSON 보조 ──

    private fun optFloat(o: JSONObject, vararg keys: String): Float? {
        for (k in keys) {
            if (!o.has(k) || o.isNull(k)) continue
            when (val v = o.opt(k)) {
                is Number -> return v.toFloat()
                is String -> v.trim().toFloatOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun optString(o: JSONObject, vararg keys: String): String {
        for (k in keys) {
            if (!o.has(k) || o.isNull(k)) continue
            val v = o.optString(k, "").trim()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun optBool(o: JSONObject, vararg keys: String): Boolean? {
        for (k in keys) {
            if (!o.has(k) || o.isNull(k)) continue
            when (val v = o.opt(k)) {
                is Boolean -> return v
                is Number -> return v.toInt() != 0
                is String -> when (v.trim().lowercase()) {
                    "true", "1", "yes", "on" -> return true
                    "false", "0", "no", "off" -> return false
                }
            }
        }
        return null
    }

    private fun hasAny(o: JSONObject, vararg keys: String): Boolean = keys.any { o.has(it) && !o.isNull(it) }

    private fun parseRect(src: JSONObject, args: JSONObject): FloatArray? {
        for (o in listOf(src, args)) {
            val v = o.opt("region") ?: o.opt("rect") ?: continue
            when (v) {
                is JSONArray -> if (v.length() >= 4) {
                    val nums = (0 until 4).map { v.optDouble(it, Double.NaN) }
                    if (nums.none { it.isNaN() }) return floatArrayOf(nums[0].toFloat(), nums[1].toFloat(), nums[2].toFloat(), nums[3].toFloat())
                }
                is String -> {
                    val parts = v.split(',', ' ', '/').mapNotNull { it.trim().toFloatOrNull() }
                    if (parts.size >= 4) return floatArrayOf(parts[0], parts[1], parts[2], parts[3])
                }
            }
        }
        val x1 = optFloat(src, "x1") ?: optFloat(args, "x1")
        val y1 = optFloat(src, "y1") ?: optFloat(args, "y1")
        val x2 = optFloat(src, "x2") ?: optFloat(args, "x2")
        val y2 = optFloat(src, "y2") ?: optFloat(args, "y2")
        if (x1 != null && y1 != null && x2 != null && y2 != null) return floatArrayOf(x1, y1, x2, y2)
        val allMiss = listOf(x1, y1, x2, y2).all { it == null }
        return if (allMiss) floatArrayOf(0f, 0f, 1f, 1f) else null
    }

    private fun parseColor(src: JSONObject, args: JSONObject): IntArray? {
        for (o in listOf(src, args)) {
            val r = optFloat(o, "r"); val g = optFloat(o, "g"); val b = optFloat(o, "b")
            if (r != null && g != null && b != null) {
                return intArrayOf(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
            }
            val c = o.opt("color") ?: o.opt("hex") ?: continue
            when (c) {
                is Number -> {
                    val n = c.toInt()
                    return intArrayOf((n shr 16) and 0xFF, (n shr 8) and 0xFF, n and 0xFF)
                }
                is String -> {
                    val h = c.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
                    if (h.length >= 6 && h.take(6).all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                        val n = h.take(6).toInt(16)
                        return intArrayOf((n shr 16) and 0xFF, (n shr 8) and 0xFF, n and 0xFF)
                    }
                    val parts = c.split(',').mapNotNull { it.trim().toIntOrNull() }
                    if (parts.size >= 3) return intArrayOf(parts[0].coerceIn(0, 255), parts[1].coerceIn(0, 255), parts[2].coerceIn(0, 255))
                }
            }
        }
        return null
    }
}
