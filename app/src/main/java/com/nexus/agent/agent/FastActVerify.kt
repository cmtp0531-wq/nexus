package com.nexus.agent.agent

import java.util.Locale

/**
 * 1.0.117 — 4층 뇌 구조 4층: Fast Act & Verify — 순수 Kotlin · 단위 테스트 대상.
 *
 *  이미 1.0.114 에 들어 있는 [ScreenEventJournal](0ms 접근성 이벤트 diff · 최근 200건/10초)을 활용해
 *  클릭·입력 직후 화면 변화 여부를 **즉시** 확인한다.
 *  - 변화가 있으면 다음 스텝 프롬프트에 핵심 diff 요약만 얇게 붙이고(최대 3줄 · 문자 상한),
 *    직전 동작이 화면 변화로 검증됐으므로 불필요한 무거운 Vision 스크린샷 호출을 건너뛴다.
 *  - 변화 없음이 즉시 감지되면 짧은 재시도 안내(같은 대상 재클릭 금지 · 다른 후보 1개)를 관찰에 붙여 시간을 아낀다.
 */
object FastActVerify {
    const val MAX_DIFF_LINES = 3
    const val MAX_DIFF_CHARS = 220
    const val MAX_PROMPT_CHARS = 320

    /** 직후 0ms 이벤트 변화가 없을 때 관찰에 붙이는 짧은 재시도 안내 */
    const val RETRY_HINT =
        "즉시 이벤트 확인: 화면 변화 없음 — 같은 대상을 다시 누르지 말고 다른 후보·스크롤·뒤로 가기 중 1개만 시도하라."

    data class Result(
        val changed: Boolean = false,
        val diffSummary: String = "",
        val retryHint: String = "",
        val promptLine: String = "",
        val canSkipVision: Boolean = false,
    )

    /**
     * [sinceMs] 이후 [ScreenEventJournal] 이벤트로 직후 변화를 판정한다.
     * @param journal 접근성 서비스의 실시간 이벤트 저널 (null 이면 아무 판정도 하지 않는다)
     * @param sinceMs 동작 실행 직전 `journalMarkMs()` 시각
     * @param actionName 방금 실행한 도구 이름
     */
    fun verify(journal: ScreenEventJournal?, sinceMs: Long, actionName: String): Result {
        if (journal == null || sinceMs <= 0L) return Result()
        val changed = journal.hasMeaningfulProgress(sinceMs)
        if (changed) {
            val diff = summarize(journal.entriesSince(sinceMs), sinceMs)
            if (diff.isBlank()) return Result()
            val prompt = ("직전 동작(${actionName.trim().ifBlank { "동작" }}) 직후 0ms 화면 이벤트: $diff").take(MAX_PROMPT_CHARS)
            return Result(
                changed = true,
                diffSummary = diff,
                retryHint = "",
                promptLine = prompt,
                canSkipVision = true,
            )
        }
        val hint = retryHint(actionName)
        return Result(changed = false, diffSummary = "", retryHint = hint, promptLine = "", canSkipVision = false)
    }

    /** 변화 없음이 즉시 확인됐을 때의 재시도 안내 (화면 조작 도구에만) */
    fun retryHint(actionName: String): String =
        if (ToolLoopGuard.isUiAction(actionName)) RETRY_HINT else ""

    /**
     * 의미 있는 이벤트만 최근 [maxLines] 줄로 얇게 요약한다.
     * 예: `[+0.08s] 선택 "동영상" (false→true) · [+0.21s] 알림 "저장됨" (×2)`
     */
    fun summarize(
        entries: List<ScreenEventJournal.Entry>,
        sinceMs: Long,
        maxLines: Int = MAX_DIFF_LINES,
    ): String {
        if (maxLines <= 0) return ""
        val meaningful = entries.filter { it.kind in ScreenEventJournal.MEANINGFUL_KINDS }
        if (meaningful.isEmpty()) return ""
        val tail = meaningful.takeLast(maxLines)
        val omitted = meaningful.size - tail.size
        val parts = mutableListOf<String>()
        if (omitted > 0) parts += "… 이전 ${omitted}건"
        for (e in tail) {
            val sec = String.format(Locale.US, "%.2f", (e.timeMs - sinceMs).coerceAtLeast(0L) / 1000.0)
            val detail = if (e.detail.isNotBlank()) " (${e.detail})" else ""
            val cnt = if (e.count > 1) " (×${e.count})" else ""
            parts += "[+${sec}s] ${e.kind.ko} \"${e.label}\"$detail$cnt"
        }
        var out = parts.joinToString(" · ")
        if (out.length > MAX_DIFF_CHARS) out = out.take(MAX_DIFF_CHARS - 1) + "…"
        return out
    }

    /** 다음 스텝 프롬프트에 붙이는 얇은 빠른 검증 블록. 변화가 없었으면 붙이지 않는다 */
    fun promptBlock(last: Result?): String {
        if (last == null || !last.changed || last.promptLine.isBlank()) return ""
        return "\n\n# 빠른 검증 (0ms 이벤트 diff)\n- ${last.promptLine}\n" +
            "- 직전 동작의 화면 변화는 이미 이벤트로 확인됐다. 이 diff 만 참고하고 같은 대상을 다시 누르지 마라."
    }

    /** 직전 동작이 0ms 이벤트로 검증됐으면 Vision 스크린샷을 건너뛴다 (강제 비전이면 유지) */
    fun shouldSkipVision(last: Result?, forceVision: Boolean): Boolean =
        !forceVision && last?.canSkipVision == true
}
