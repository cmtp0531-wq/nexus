package com.nexus.agent.agent

/**
 * 1.0.32 — 롤링 대화 요약(토큰 절약 + 모든 AI·모드 간 맥락 유지).
 *
 * 예전에는 최근 16턴×600자(최대 9,600자)를 통째로 넘겼고, 검색·심층리서치 경로에서는
 * `sources.isNotEmpty()`일 때 대화 자체를 넘기지 않아 다른 AI·모드로 전환하면 앞 대화가 끊겼다.
 * 이제는
 *  - 최근 [KEEP_RECENT_TURNS]턴(5턴)은 원문(각 최대 [RECENT_TURN_MAX_CHARS] = 450자)으로 유지하고
 *  - 그보다 오래된 대화는 [ROLLING_SUMMARY_MAX_CHARS] = 400자 내외의 `rollingSummary` 하나로 압축해
 *  - [buildContextBlock] 이 `[이전 대화 요약]` + `[최근 대화]` 를 합쳐 최대 약 [CONTEXT_BLOCK_MAX_CHARS] = 2,500자로
 *    컴팩트하게 조립한다.
 *
 * LLM 증분 요약은 `AgentEngine` 이 `app.router` 로 비동기 실행하고, 실패·키 없음·타임아웃이면
 * 이 파일의 규칙 기반 [fallbackSummary] (핵심 문장 추출)가 폴백으로 요약을 유지한다.
 */
object ConversationMemory {
    /** 원문 그대로 유지하는 최근 대화 턴(메시지) 수 */
    const val KEEP_RECENT_TURNS = 5
    /** 최근 턴 원문 하나의 최대 길이 */
    const val RECENT_TURN_MAX_CHARS = 450
    /** 롤링 요약 최대 길이 (400자 내외) */
    const val ROLLING_SUMMARY_MAX_CHARS = 400
    /** 최종 컨텍스트 블록([이전 대화 요약] + [최근 대화]) 최대 길이 (약 2,500자 내외) */
    const val CONTEXT_BLOCK_MAX_CHARS = 2500
    /** 증분 요약 입력 상한 */
    const val SUMMARY_INPUT_MAX_CHARS = 3000
    /** 폴백 요약에서 문장 하나를 자를 때의 최대 길이 */
    const val SUMMARY_LINE_MAX_CHARS = 140

    /** 컨텍스트 블록의 섹션 머리글(테스트·검증용 상수) */
    const val SUMMARY_HEADER = "[이전 대화 요약]"
    const val RECENT_HEADER = "[최근 대화]"

    private val WS = Regex("\\s+")
    private val SENTENCE_SPLIT = Regex("(?<=[.!?。！？])\\s+|\\n+")
    private val TRIVIAL_EXACT = setOf(
        "안녕", "안녕하세요", "고마워", "고맙습니다", "감사합니다", "고마워요",
        "아니야", "아니", "응", "네", "넹", "ㅇㅇ", "ㅋㅋ", "ㅋㅋㅋ", "좋아", "알겠어", "오케이", "ok",
    )

    /**
     * 대화 목록을 (오래된 턴들, 최근 [KEEP_RECENT_TURNS]턴)으로 나눈다.
     * 턴이 5개 이하면 전부 최근이고 오래된 턴은 비어 있다.
     */
    fun split(turns: List<Pair<String, String>>): Pair<List<Pair<String, String>>, List<Pair<String, String>>> {
        if (turns.size <= KEEP_RECENT_TURNS) return emptyList<Pair<String, String>>() to turns.toList()
        val cut = turns.size - KEEP_RECENT_TURNS
        return turns.subList(0, cut).toList() to turns.subList(cut, turns.size).toList()
    }

    /** 한 턴을 `화자: 내용` 한 줄로 정리한다(공백 정리 + 최대 길이 제한). */
    fun formatTurn(turn: Pair<String, String>, maxChars: Int = RECENT_TURN_MAX_CHARS): String {
        val who = turn.first.trim().ifEmpty { "사용자" }
        val clean = turn.second.replace(WS, " ").trim()
        val cut = clip(clean, maxChars.coerceAtLeast(8))
        return "$who: $cut"
    }

    private fun clip(s: String, max: Int): String {
        if (s.length <= max) return s
        return s.take((max - 1).coerceAtLeast(1)).trimEnd() + "…"
    }

    /** 뒤쪽(최신)을 남기고 앞을 잘라 최대 길이에 맞춘다 — 롤링 요약용. */
    private fun clipTail(s: String, max: Int): String {
        if (s.length <= max) return s
        val start = (s.length - (max - 1)).coerceAtLeast(0)
        val window = s.substring(start)
        val sep = window.indexOf(" · ")
        val tail = if (sep in 0 until window.length / 2) window.substring(sep + 3) else window
        return ("…" + tail.trim()).take(max)
    }

    private fun isTrivial(s: String): Boolean {
        val t = s.trim().trimEnd('.', '!', '?', '~', '…')
        if (t.length < 6) return true
        if (t.lowercase() in TRIVIAL_EXACT) return true
        // 첫 인사말("안녕하세요, NOX 입니다. 무엇을 할까요?") 같은 시작 인사는 요약에서 뺀다
        if ((t.startsWith("안녕하세요") || t.startsWith("안녕,")) && t.length < 45) return true
        if (t.contains("무엇을 할까요") || t.contains("도와드릴까요") || t.contains("도와줄까")) return true
        return false
    }

    private fun keySentences(turn: Pair<String, String>): List<String> {
        val text = turn.second.replace(WS, " ").trim()
        if (text.isEmpty()) return emptyList()
        return text.split(SENTENCE_SPLIT)
            .map { it.trim() }
            .filter { it.length >= 8 && !isTrivial(it) }
    }

    /**
     * 규칙 기반 핵심 문장 추출 폴백 요약 — LLM을 못 쓸 때(키 없음·실패·타임아웃)도
     * 오래된 대화의 핵심을 400자 내외로 유지한다.
     * [previous] 가 있으면 뒤에 새 핵심 문장을 이어 붙이고, 400자를 넘으면 오래된 앞부분부터
     * 잘라 최신 맥락을 남긴다(롤링).
     */
    fun fallbackSummary(older: List<Pair<String, String>>, previous: String = ""): String {
        val prev = cleanSummary(previous, ROLLING_SUMMARY_MAX_CHARS)
        if (older.isEmpty()) return prev
        val picked = mutableListOf<String>()
        // 오래된 대화를 시간 순서대로 훑되, 사용자 발화(요청·질문)에서 핵심 문장을 먼저 챙긴다
        val ordered = older.filter { it.first.trim() == "사용자" } + older.filter { it.first.trim() != "사용자" }
        for (turn in ordered) {
            val sentence = keySentences(turn).firstOrNull() ?: continue
            val line = clip(sentence, SUMMARY_LINE_MAX_CHARS)
            if (picked.none { it == line }) picked += line
            if (picked.size >= 8) break
        }
        if (picked.isEmpty()) return prev
        val merged = if (prev.isBlank()) picked.joinToString(" · ") else prev + " · " + picked.joinToString(" · ")
        return if (merged.length <= ROLLING_SUMMARY_MAX_CHARS) merged else clipTail(merged, ROLLING_SUMMARY_MAX_CHARS)
    }

    /** 모델이 돌려준 요약을 한 줄·최대 길이로 다듬는다. 머리글·목록 기호·줄바꿈을 정리한다. */
    fun cleanSummary(raw: String, max: Int = ROLLING_SUMMARY_MAX_CHARS): String {
        if (raw.isBlank()) return ""
        val lines = raw.replace("\r", "\n").lines()
            .map { it.trim().trimStart('#', '-', '*', '>', '•').trim() }
            .filter {
                it.isNotEmpty() &&
                    !it.startsWith(SUMMARY_HEADER) &&
                    !it.startsWith(RECENT_HEADER) &&
                    it != "이전 대화 요약" &&
                    it != "최근 대화" &&
                    !it.startsWith("```")
            }
        val oneLine = lines.joinToString(" ").replace(WS, " ").trim()
        return clip(oneLine, max.coerceAtLeast(8))
    }

    /** 증분 요약을 시키는 시스템 프롬프트 */
    fun summarySystem(agentName: String = "NOX"): String {
        val name = agentName.trim().ifEmpty { "NOX" }
        return "너는 ${name} 대화의 '이전 대화 요약' 담당이다. 오래된 대화를 400자 이내 한국어 한 단락으로 압축해 이어지는 대화의 맥락을 유지한다.\n" +
            "- 사용자의 목표·요청·선호·결정·중요한 사실(이름·날짜·숫자)과 아직 끝나지 않은 일만 남긴다.\n" +
            "- 인사·감탄·중복·추측은 버리고, 다른 AI·모델·모드로 바뀌어도 맥락이 이어지도록 핵심을 적는다.\n" +
            "- 출력은 요약 문장 하나만. 제목·불릿·설명·따옴표 없이 400자 이내로 답한다."
    }

    /** [previous] 요약과 새로 오래된 턴 [older] 를 합쳐 새 요약을 만들게 하는 사용자 프롬프트 */
    fun summaryUser(previous: String, older: List<Pair<String, String>>, maxTurns: Int = 12): String {
        val sb = StringBuilder()
        val prev = cleanSummary(previous, ROLLING_SUMMARY_MAX_CHARS)
        if (prev.isNotBlank()) sb.append("# 이전까지의 요약\n").append(prev).append("\n\n")
        sb.append("# 새로 지나간 대화\n")
        older.takeLast(maxTurns).forEach { (who, text) ->
            sb.append(who.trim().ifEmpty { "사용자" }).append(": ")
                .append(clip(text.replace(WS, " ").trim(), RECENT_TURN_MAX_CHARS)).append('\n')
        }
        sb.append("\n위 내용을 합쳐 400자 이내의 새 요약 한 단락만 써라.")
        val out = sb.toString()
        return if (out.length > SUMMARY_INPUT_MAX_CHARS) out.take(SUMMARY_INPUT_MAX_CHARS) else out
    }

    /**
     * `[이전 대화 요약]` + `[최근 대화]` 를 합친 컴팩트 컨텍스트 블록(최대 [maxChars]).
     *  - 요약은 최대 400자([ROLLING_SUMMARY_MAX_CHARS]).
     *  - 최근 턴은 각 최대 450자([RECENT_TURN_MAX_CHARS])로, 최신 턴부터 우선 채우고
     *    예산을 넘으면 가장 오래된 턴부터 줄이거나 뺀다.
     *  - 결과 길이는 항상 [maxChars] 이하이며, 비어 있으면 빈 문자열을 돌려준다.
     */
    fun buildContextBlock(
        summary: String,
        recentTurns: List<Pair<String, String>>,
        maxChars: Int = CONTEXT_BLOCK_MAX_CHARS,
    ): String {
        val limit = maxChars.coerceAtLeast(64)
        val s = cleanSummary(summary, ROLLING_SUMMARY_MAX_CHARS)
        val recent = recentTurns.takeLast(KEEP_RECENT_TURNS)
        if (s.isBlank() && recent.isEmpty()) return ""
        val head = if (s.isNotBlank()) "$SUMMARY_HEADER\n$s\n\n" else ""
        if (recent.isEmpty()) return head.trim().take(limit)
        val header = "$RECENT_HEADER\n"
        val budget = limit - head.length - header.length
        if (budget <= 0) return head.trim().take(limit)
        val chosen = ArrayDeque<String>()
        var used = 0
        for (turn in recent.asReversed()) {
            val line = formatTurn(turn, RECENT_TURN_MAX_CHARS)
            val sep = if (chosen.isEmpty()) 0 else 1
            if (used + sep + line.length <= budget) {
                chosen.addFirst(line)
                used += sep + line.length
            } else {
                val left = budget - used - sep
                if (left >= 24) chosen.addFirst(clip(line, left))
                break
            }
        }
        if (chosen.isEmpty()) return head.trim().take(limit)
        return (head + header + chosen.joinToString("\n")).take(limit).trimEnd()
    }
}
