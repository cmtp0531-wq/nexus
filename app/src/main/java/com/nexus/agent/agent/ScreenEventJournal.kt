package com.nexus.agent.agent

import java.util.Locale

/**
 * NOX 1.0.114 — 실시간 화면 변화 링 버퍼 (순수 Kotlin · Android 의존성 없음).
 *
 * 접근성 서비스([NexusAccessibilityService])가 onAccessibilityEvent 로 받는 이벤트를
 * 0ms 지연(폴링 없음)으로 최근 [MAX_EVENTS]건 / [RETENTION_MS] 동안 링 버퍼에 기록한다.
 * AI 는 비전 없이도 [formatSince] 로 "방금 화면에서 무슨 일이 있었는지"(토스트·버튼 토글·
 * 타이머·카메라 셔터 반응 등)를 글로 읽고, [hasMeaningfulProgress] 로 실제 진전이 있었는지 판정한다.
 *
 * - 같은 `(pkg, kind, label, detail)` 이 [DEDUP_WINDOW_MS] 안에 반복되면 중복으로 쌓지 않고 count 만 올린다 (×N).
 * - [Kind.CONTENT] · [Kind.FOCUS] 만 단독으로 뜬 것은 배경 애니메이션·시계·배터리 같은 노이즈로 보고 진전으로 치지 않는다.
 * - 모든 공개 메서드는 스레드 안전(@Synchronized)이다.
 */
class ScreenEventJournal(
    private val maxEvents: Int = MAX_EVENTS,
    private val retentionMs: Long = RETENTION_MS,
) {

    enum class Kind(val ko: String) {
        CLICK("클릭"),
        SELECT("선택"),
        CHECK("체크"),
        FOCUS("포커스"),
        TEXT("텍스트"),
        SCROLL("스크롤"),
        WINDOW("창"),
        CONTENT("내용"),
        TOAST("알림"),
    }

    data class Entry(
        val timeMs: Long,
        val pkg: String,
        val kind: Kind,
        val label: String,
        val detail: String = "",
        val count: Int = 1,
    )

    companion object {
        const val MAX_EVENTS = 200
        const val RETENTION_MS = 10_000L
        const val DEDUP_WINDOW_MS = 100L
        const val MAX_LABEL_CHARS = 48
        const val MAX_DETAIL_CHARS = 120
        const val MAX_LINE_CHARS = 140
        const val MAX_TOTAL_CHARS = 1500

        /**
         * 진전으로 인정하는 이벤트 종류.
         * CONTENT(배경 애니메이션·시계·배터리 등) 와 FOCUS 만 단독으로 뜬 것은 노이즈라 진전으로 보지 않는다.
         */
        val MEANINGFUL_KINDS: Set<Kind> = setOf(
            Kind.CLICK, Kind.SELECT, Kind.CHECK, Kind.TEXT, Kind.SCROLL, Kind.WINDOW, Kind.TOAST,
        )
    }

    private val ring = ArrayDeque<Entry>()

    private fun clean(s: String, max: Int): String {
        val one = s.replace(Regex("\\s+"), " ").trim()
        return if (one.length > max) one.substring(0, max - 1) + "…" else one
    }

    /**
     * 이벤트 1건을 기록한다. [timeMs] 는 업타임 밀리초(SystemClock.uptimeMillis 기준).
     * 같은 내용이 직전 항목과 [DEDUP_WINDOW_MS] 이내로 반복되면 새 항목을 쌓지 않고 count 만 올린다.
     */
    @Synchronized
    fun add(timeMs: Long, pkg: String, kind: Kind, label: String, detail: String = ""): Entry? {
        val lab = clean(label, MAX_LABEL_CHARS).ifBlank {
            pkg.substringAfterLast('.').ifBlank { kind.ko }
        }
        val det = clean(detail, MAX_DETAIL_CHARS)
        prune(timeMs)
        val last = ring.lastOrNull()
        if (last != null && last.pkg == pkg && last.kind == kind && last.label == lab && last.detail == det &&
            timeMs >= last.timeMs && timeMs - last.timeMs <= DEDUP_WINDOW_MS
        ) {
            val merged = last.copy(count = last.count + 1)
            ring.removeLast()
            ring.addLast(merged)
            return merged
        }
        val entry = Entry(timeMs, pkg, kind, lab, det)
        ring.addLast(entry)
        while (ring.size > maxEvents) ring.removeFirst()
        return entry
    }

    private fun prune(now: Long) {
        val cutoff = now - retentionMs
        if (ring.any { it.timeMs < cutoff }) ring.removeAll { it.timeMs < cutoff }
    }

    /** 링 버퍼 전체 사본 (오래된 것 → 최신 순) */
    @Synchronized
    fun snapshot(): List<Entry> = ring.toList()

    @Synchronized
    fun size(): Int = ring.size

    @Synchronized
    fun clear() {
        ring.clear()
    }

    /** [sinceMs] 이후에 기록된 항목만 (오래된 것 → 최신 순) */
    @Synchronized
    fun entriesSince(sinceMs: Long): List<Entry> = ring.filter { it.timeMs >= sinceMs }

    /**
     * [sinceMs] 이후 의미 있는 진전(창 전환·토스트·텍스트 변경·체크/선택 상태 변화·클릭 반응·스크롤)이 있었는지.
     * CONTENT·FOCUS 만 단독으로 있었던 것은 노이즈로 보고 false 를 돌려준다.
     */
    @Synchronized
    fun hasMeaningfulProgress(sinceMs: Long): Boolean =
        ring.any { it.timeMs >= sinceMs && it.kind in MEANINGFUL_KINDS }

    /**
     * AI 프롬프트에 넣을 텍스트 요약. [sinceMs] 기준 경과 시간과 함께
     * `[+0.08s] 선택 "동영상" (false→true)` 형식으로 최대 [maxLines] 줄 · 길이 상한 안에서 돌려준다.
     * 같은 내용이 연속되면 `(×N)` 으로 압축된다.
     */
    @Synchronized
    fun formatSince(sinceMs: Long, maxLines: Int = 12): String {
        if (maxLines <= 0) return ""
        val all = ring.filter { it.timeMs >= sinceMs }
        if (all.isEmpty()) return ""
        val shown: List<Entry>
        var omitted = 0
        if (all.size > maxLines) {
            if (maxLines == 1) {
                shown = listOf(all.last())
            } else {
                shown = all.takeLast(maxLines - 1)
                omitted = all.size - shown.size
            }
        } else {
            shown = all
        }
        val sb = StringBuilder()
        var lines = 0
        if (omitted > 0) {
            sb.append("… 이전 ").append(omitted).append("건 생략")
            lines++
        }
        for (e in shown) {
            if (lines >= maxLines) break
            val line = formatEntry(e, sinceMs)
            if (sb.length + line.length + 1 > MAX_TOTAL_CHARS) break
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(line)
            lines++
        }
        return sb.toString()
    }

    private fun formatEntry(e: Entry, sinceMs: Long): String {
        val elapsedMs = (e.timeMs - sinceMs).coerceAtLeast(0L)
        val sec = String.format(Locale.US, "%.2f", elapsedMs / 1000.0)
        val head = "[+${sec}s] ${e.kind.ko} \""
        val tail = buildString {
            if (e.detail.isNotBlank()) append(" (").append(e.detail).append(')')
            if (e.count > 1) append(" (×").append(e.count).append(')')
        }
        val raw = head + e.label + "\"" + tail
        if (raw.length <= MAX_LINE_CHARS) return raw
        // 라벨을 줄여서 (×N) 같은 꼬리는 최대한 남긴다
        val room = MAX_LINE_CHARS - head.length - 1 - tail.length
        if (room >= 2) {
            val cut = head + e.label.take(room - 1) + "…\"" + tail
            if (cut.length <= MAX_LINE_CHARS) return cut
        }
        return raw.substring(0, MAX_LINE_CHARS - 1) + "…"
    }
}
