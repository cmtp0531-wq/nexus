package com.nexus.agent.agent

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.0.120 — 진단 로그: 최근 [MAX_EVENTS]건의 실행 이벤트를 메모리 링 버퍼에 기록한다 (순수 Kotlin · Android 의존성 없음 · 단위 테스트 대상).
 *
 *  무엇을 남기나:
 *   - 도구 이름 + 인자 요약, 성공/실패 여부, 차단·경고 사유(PhaseGate · ToolLoopGuard · LoopGuard)
 *   - open_app 매칭 결과(어느 앱을 열었는지 · 이미 열려 있었는지)
 *   - 호출한 모델명 + 역할([DeviceModelPolicy.ROLE_SMART] 상위(생각) / [DeviceModelPolicy.ROLE_FAST] 빠름(조작)) + 소요 시간(ms)
 *
 *  - 오래된 항목부터 밀어내며 절대 [MAX_EVENTS]건을 넘지 않는다.
 *  - [Filter] 로 '전체 / 차단 / 오류' 만 골라 볼 수 있고, [formatLine]·[formatAll] 로 클립보드 복사용 텍스트를 만든다.
 *  - 모든 공개 메서드는 스레드 안전(@Synchronized)이다.
 */
object DiagnosticLog {

    /** 링 버퍼 최대 건수 — 최근 150건만 메모리에 유지한다 */
    const val MAX_EVENTS = 150
    const val MAX_TOOL_CHARS = 32
    const val MAX_ARGS_CHARS = 72
    const val MAX_DETAIL_CHARS = 220
    const val MAX_MODEL_CHARS = 48
    const val MAX_ROLE_CHARS = 24
    const val MAX_LINE_CHARS = 520

    enum class Kind(val ko: String, val blocked: Boolean = false, val error: Boolean = false) {
        TOOL("도구"),
        OPEN_APP("앱 열기"),
        WARN("경고"),
        BLOCK("차단", blocked = true),
        PHASE("단계 차단", blocked = true),
        ERROR("오류", error = true),
        INFO("정보"),
    }

    enum class Filter(val ko: String) {
        ALL("전체"),
        BLOCK("차단"),
        ERROR("오류");

        fun matches(e: Event): Boolean = when (this) {
            ALL -> true
            BLOCK -> e.kind.blocked
            ERROR -> e.kind.error || !e.ok
        }
    }

    data class Event(
        /** 기록 순번(고유 키) */
        val seq: Long = 0L,
        val timeMs: Long = 0L,
        val kind: Kind = Kind.INFO,
        val tool: String = "",
        val args: String = "",
        val ok: Boolean = true,
        val detail: String = "",
        val model: String = "",
        /** 이 스텝을 호출한 역할 — 상위(생각) · 빠름(조작) */
        val role: String = "",
        val durationMs: Long = 0L,
    )

    private val ring = ArrayDeque<Event>()
    private var seqCounter = 0L
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.KOREA)

    private fun clean(s: String, max: Int): String {
        val one = s.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= max) one else one.take((max - 1).coerceAtLeast(1)) + "…"
    }

    /** 이벤트 1건을 링 버퍼에 기록한다. 상한을 넘으면 가장 오래된 항목부터 밀어낸다. */
    @Synchronized
    fun add(event: Event): Event {
        val cleaned = event.copy(
            seq = ++seqCounter,
            tool = clean(event.tool, MAX_TOOL_CHARS),
            args = clean(event.args, MAX_ARGS_CHARS),
            detail = clean(event.detail, MAX_DETAIL_CHARS),
            model = clean(event.model, MAX_MODEL_CHARS),
            role = clean(event.role, MAX_ROLE_CHARS),
            durationMs = event.durationMs.coerceAtLeast(0L),
        )
        ring.addLast(cleaned)
        while (ring.size > MAX_EVENTS) ring.removeFirst()
        return cleaned
    }

    /** 편의 기록 함수 — [timeMs] 를 생략하면 현재 시각 */
    fun record(
        kind: Kind,
        tool: String = "",
        args: String = "",
        ok: Boolean = true,
        detail: String = "",
        model: String = "",
        role: String = "",
        durationMs: Long = 0L,
        timeMs: Long = System.currentTimeMillis(),
    ): Event = add(Event(0L, timeMs, kind, tool, args, ok, detail, model, role, durationMs))

    /** 링 버퍼 사본 (오래된 것 → 최신 순) · [filter] 로 전체/차단/오류만 고른다 */
    @Synchronized
    fun snapshot(filter: Filter = Filter.ALL): List<Event> = ring.filter { filter.matches(it) }

    /** 전체 기록 건수 (필터 무관) */
    @Synchronized
    fun size(): Int = ring.size

    @Synchronized
    fun clear() {
        ring.clear()
    }

    /** 인자 문자열 요약: 중괄호·따옴표를 걷어 내고 공백을 정리해 한 줄로 줄인다 */
    fun argsBrief(raw: String): String =
        clean(raw.replace("{", "").replace("}", "").replace("\"", ""), MAX_ARGS_CHARS)

    /** HH:mm:ss 시각 라벨 */
    fun formatTime(timeMs: Long): String = synchronized(timeFmt) { timeFmt.format(Date(timeMs)) }

    /** 한 건을 클립보드·목록용 한 줄 텍스트로: `09:33:12 OK [도구] click(text=검색) · 관찰 · 모델 gemini · 빠름(조작) · 420ms` */
    fun formatLine(e: Event): String {
        val sb = StringBuilder()
        sb.append(formatTime(e.timeMs)).append(' ')
        sb.append(if (e.ok) "OK" else "FAIL").append(' ')
        sb.append('[').append(e.kind.ko).append("] ")
        if (e.tool.isNotBlank()) {
            sb.append(e.tool)
            if (e.args.isNotBlank()) sb.append('(').append(e.args).append(')')
        }
        if (e.detail.isNotBlank()) sb.append(" · ").append(e.detail)
        if (e.model.isNotBlank()) sb.append(" · 모델 ").append(e.model)
        if (e.role.isNotBlank()) sb.append(" · ").append(e.role)
        if (e.durationMs > 0L) sb.append(" · ").append(e.durationMs).append("ms")
        val line = sb.toString().replace(Regex("\\s+"), " ").trim()
        return if (line.length <= MAX_LINE_CHARS) line else line.take(MAX_LINE_CHARS - 1) + "…"
    }

    /** 필터에 맞는 전체 기록을 줄바꿈 텍스트로 — 복사 버튼용 */
    @Synchronized
    fun formatAll(filter: Filter = Filter.ALL): String = snapshot(filter).joinToString("\n") { formatLine(it) }
}

/**
 * 1.0.123 — 화면 조작 한 스텝의 구간별 지연 한 줄 요약 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 제보: "지금 그리고 반응 속도가 6000ms임" → 매 화면 조작 스텝마다
 *  `캡처 Nms · OCR Nms · 모델(이름) Nms · 실행 Nms · 합계 Nms (목표 1000ms)` 를 진단 로그에 남겨
 *  6초가 어디서 나오는지 단번에 보이게 한다.
 *  응답속도 목표 [TARGET_MS] (1000ms)를 넘긴 구간에는 `[느림]` 태그를 붙여 어떤 모델/구간이 1초를 넘겼는지 즉시 보이게 한다.
 */
object StepLatency {
    /** 목표 반응속도 (1000ms) */
    const val TARGET_MS = 1000L
    const val SLOW_TAG = "[느림]"

    fun tag(ms: Long, targetMs: Long = TARGET_MS): String = if (ms > targetMs) SLOW_TAG else ""

    /**
     * 1.0.125 — 클릭 자체(dispatchGesture 완료까지) 걸린 시간 한 줄.
     * 실행 전체(대기·재확인·스냅샷 포함)와 분리해 진단 로그에 남김으로써 클릭이 느린지 전후 확인이 느린지 단번에 보이게 한다.
     */
    fun tapLabel(tapMs: Long): String = "클릭 실행(tap) ${tapMs.coerceAtLeast(0L)}ms"

    fun format(
        captureMs: Long,
        ocrMs: Long,
        modelName: String,
        modelMs: Long,
        execMs: Long,
        totalMs: Long,
        targetMs: Long = TARGET_MS,
    ): String {
        fun n(v: Long): Long = v.coerceAtLeast(0L)
        fun part(label: String, v: Long): String = "$label ${n(v)}ms" + tag(n(v), targetMs)
        val name = modelName.trim().replace(Regex("\\s+"), " ").take(36).ifBlank { "없음" }
        return listOf(
            part("캡처", captureMs),
            part("OCR", ocrMs),
            part("모델($name)", modelMs),
            part("실행", execMs),
            part("합계", totalMs),
        ).joinToString(" · ") + " (목표 ${targetMs}ms)"
    }
}
