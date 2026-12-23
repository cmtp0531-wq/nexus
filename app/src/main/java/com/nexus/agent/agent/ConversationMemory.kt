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
        // 1.0.51 — 자동 시작 인사는 더 이상 삽입하지 않지만, 옛 대화 기록에 남은
        // 예전 시작 인사말("안녕하세요, NOX 입니다. 무엇을 할까요?")은 요약에서 뺀다
        if ((t.startsWith("안녕하세요") || t.startsWith("안녕,")) && t.length < 45) return true
        if (t.contains("무엇을 할까요") || t.contains("도와드릴까요") || t.contains("도와줄까")) return true
        // 1.0.51 — 옛 시작 인사말 뒷문장("말하거나 입력해 주세요.")도 요약에서 뺀다
        if (t.contains("말하거나 입력해 주세요")) return true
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

    // ─────────── 1.0.48 — 롤링 요약 LLM 제거 · 최근 8턴 원문 + 로컬 키워드 검색(RAG) 원문 복원 ───────────

    /** 원문 그대로 유지하는 최근 대화 턴 수 (1.0.48: 5 → 8) */
    const val RECENT_RAW_TURNS = 8
    /** 현재 질문의 키워드로 찾아 원문 그대로 복원하는 옛날 턴 최대 개수 */
    const val RELATED_OLD_MAX_TURNS = 4
    /** 원문 그대로 유지하는 턴 하나의 최대 길이 (1.0.58: 600 → 1,500 — 직전 답변의 뒷부분까지 보존) */
    const val RAW_TURN_MAX_CHARS = 1500
    /** 1.0.58 — 가장 최근 [LATEST_FULL_TURNS]턴은 이 길이까지 온전히 보존한다 */
    const val LATEST_TURN_MAX_CHARS = 2500
    /** 1.0.58 — 최대 [LATEST_TURN_MAX_CHARS]까지 온전히 보존하는 최신 턴 수 (2~3턴) */
    const val LATEST_FULL_TURNS = 3
    /** 원문 컨텍스트 블록(관련 옛날 원문 + 최근 8턴) 전체 최대 길이 (1.0.58: 7,000 → 12,000) */
    const val RAW_CONTEXT_MAX_CHARS = 12000
    /** 질문에서 뽑는 핵심 키워드 최대 개수 */
    const val MAX_KEYWORDS = 12
    /** 키워드로 복원한 옛날 대화 원문 섹션 머리글 */
    const val RELATED_HEADER = "[관련 이전 대화 원문]"

    private val KEYWORD_SPLIT = Regex("[^\\p{L}\\p{N}]+")
    private val KO_SUFFIXES = listOf(
        "에서", "에게", "으로", "까지", "부터", "처럼", "보다", "이랑", "하고", "이란",
        "입니다", "이에요", "예요", "이야", "은", "는", "이", "가", "을", "를", "에", "의", "로", "도", "만", "과", "와", "랑", "요", "죠", "야",
    )
    private val STOPWORDS = setOf(
        "그리고", "그래서", "그러면", "그런데", "하지만", "근데", "그냥", "좀", "좀더", "다시",
        "이거", "그거", "저거", "이것", "그것", "저것", "나를", "너를", "내가", "네가", "제가", "우리", "너는", "나는",
        "해줘", "해줄래", "해봐", "알려줘", "보여줘", "만들어줘", "써줘", "골라줘", "있어", "없어", "뭐야", "뭐지", "뭔데",
        "어떻게", "언제", "어디", "누가", "왜", "하는", "되는", "이런", "그런", "저런", "부터", "까지", "에서", "에게", "으로",
        "하고", "보다", "처럼", "같이", "관련", "대해", "대한", "이야기", "질문", "답변", "다음", "이번", "지금", "오늘",
        "뭐였지", "뭐였어", "뭔지", "뭐예요", "뭐에요", "뭐가", "뭘", "어땠지", "할까", "할래", "인가", "인지", "인데",
        "please", "the", "and", "for", "with", "that", "this", "what", "how",
    )

    private fun stripKoreanSuffix(word: String): String {
        for (s in KO_SUFFIXES) {
            if (word.length - s.length >= 2 && word.endsWith(s)) return word.dropLast(s.length)
        }
        return word
    }

    /**
     * 1.0.48 — 질문에서 핵심 키워드(2글자 이상 단어·고유명사)를 0ms 로컬 규칙으로 추출한다.
     *  - 구두점·공백으로 나누고, 흔한 조사·어미를 떼어 어간도 후보로 둔다 (예: "개츠비를" → "개츠비를", "개츠비").
     *  - "그리고·해줘·어떻게" 같은 불용어와 1글자 단어는 제외하고 최대 [MAX_KEYWORDS]개. 
     */
    fun extractKeywords(question: String): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in KEYWORD_SPLIT.split(question)) {
            val k = raw.trim()
            if (k.length < 2) continue
            if (k.lowercase() in STOPWORDS) continue
            if (out.size < MAX_KEYWORDS) out += k
            val stem = stripKoreanSuffix(k)
            if (stem.length >= 2 && stem != k && stem.lowercase() !in STOPWORDS && out.size < MAX_KEYWORDS) out += stem
        }
        return out.toList()
    }

    /** 최근 [RECENT_RAW_TURNS]턴을 원문 그대로, 그 이전은 옛날 턴으로 나눈다. */
    fun splitRecent(
        turns: List<Pair<String, String>>,
        keep: Int = RECENT_RAW_TURNS,
    ): Pair<List<Pair<String, String>>, List<Pair<String, String>>> {
        val k = keep.coerceAtLeast(1)
        if (turns.size <= k) return emptyList<Pair<String, String>>() to turns.toList()
        val cut = turns.size - k
        return turns.subList(0, cut).toList() to turns.subList(cut, turns.size).toList()
    }

    /**
     * 1.0.48 — 옛날 대화 [older] 중 현재 질문 키워드와 매칭되는 관련 턴 원문을 최대 [maxTurns]개 돌려준다.
     *  - 매칭 키워드가 많은 턴 우선, 동점은 최신 턴 우선. 결과는 시간순(오래된 → 최신)으로 정렬해 맥락이 자연스럽게 읽힌다.
     *  - 인사말·너무 짧은 턴은 매칭에서 제외한다.
     */
    fun relatedOldTurns(
        older: List<Pair<String, String>>,
        question: String,
        maxTurns: Int = RELATED_OLD_MAX_TURNS,
    ): List<Pair<String, String>> {
        val keywords = extractKeywords(question)
        if (keywords.isEmpty() || older.isEmpty()) return emptyList()
        val hits = older.mapIndexedNotNull { idx, turn ->
            if (isTrivial(turn.second)) return@mapIndexedNotNull null
            val hay = (turn.first + " " + turn.second).lowercase()
            val score = keywords.count { kw -> hay.contains(kw.lowercase()) }
            if (score > 0) Triple(idx, score, turn) else null
        }
        return hits
            .sortedWith(compareByDescending<Triple<Int, Int, Pair<String, String>>> { it.second }.thenByDescending { it.first })
            .take(maxTurns.coerceIn(1, RELATED_OLD_MAX_TURNS))
            .sortedBy { it.first }
            .map { it.third }
    }

    /**
     * 1.0.58 — LlmRequest.historyTurns 로 넘길 최근 턴 목록 (first = "user"/"assistant", second = 원문).
     *  - 최신 [LATEST_FULL_TURNS]턴은 [LATEST_TURN_MAX_CHARS]=2,500자까지, 그 앞은 [RAW_TURN_MAX_CHARS]=1,500자까지 보존한다.
     *  - 코드·설명·번호 목록의 줄바꿈을 살리기 위해 공백을 접지 않고 그대로 둔다(앞뒤 공백만 정리).
     */
    fun toHistoryTurns(
        turns: List<Pair<String, String>>,
        limit: Int = RECENT_RAW_TURNS,
    ): List<Pair<String, String>> {
        val recent = turns.takeLast(limit.coerceAtLeast(1))
        return recent.mapIndexed { idx, (who, text) ->
            val fromEnd = recent.size - idx
            val cap = if (fromEnd <= LATEST_FULL_TURNS) LATEST_TURN_MAX_CHARS else RAW_TURN_MAX_CHARS
            val speaker = who.trim()
            val role = if (speaker == "사용자" || speaker.equals("user", true)) "user" else "assistant"
            role to clip(text.trim(), cap)
        }
    }

    /**
     * 1.0.58 — 전체 원문 컨텍스트에서 [최근 대화] 구역을 빼고, 키워드로 찾은 [관련 이전 대화 원문]과
     * 앞쪽의 답장 인용 같은 머리말만 남긴다. (멀티턴 messages 로 최근 턴을 따로 보낼 때 중복 덤프 방지)
     */
    fun relatedOnlyContext(context: String, maxChars: Int = RAW_CONTEXT_MAX_CHARS): String {
        val c = context.trim()
        if (c.isEmpty()) return ""
        val idx = c.indexOf(RECENT_HEADER)
        val head = if (idx >= 0) c.substring(0, idx).trim() else c
        return head.take(maxChars.coerceAtLeast(64)).trim()
    }

    /**
     * 1.0.48 — `[관련 이전 대화 원문]` + `[최근 대화]` 원문 컨텍스트 블록.
     * 1.0.58 — 최근 턴은 최신 3턴까지 2,500자, 나머지는 1,500자까지 보존하고 전체는 12,000자 이내.
     */
    fun rawContextBlock(
        relatedOld: List<Pair<String, String>>,
        recentTurns: List<Pair<String, String>>,
        maxChars: Int = RAW_CONTEXT_MAX_CHARS,
    ): String {
        val limit = maxChars.coerceAtLeast(128)
        val recent = recentTurns.takeLast(RECENT_RAW_TURNS)
        val recentBlock = if (recent.isEmpty()) "" else
            RECENT_HEADER + "\n" + recent.mapIndexed { idx, turn ->
                val fromEnd = recent.size - idx
                val cap = if (fromEnd <= LATEST_FULL_TURNS) LATEST_TURN_MAX_CHARS else RAW_TURN_MAX_CHARS
                formatTurn(turn, cap)
            }.joinToString("\n")
        val relatedLines = relatedOld.take(RELATED_OLD_MAX_TURNS).map { formatTurn(it, RAW_TURN_MAX_CHARS) }
        if (recentBlock.isEmpty() && relatedLines.isEmpty()) return ""
        if (recentBlock.isEmpty()) return (RELATED_HEADER + "\n" + relatedLines.joinToString("\n")).take(limit).trimEnd()
        val budgetForRelated = limit - recentBlock.length - 2 - RELATED_HEADER.length - 1
        if (budgetForRelated <= 24 || relatedLines.isEmpty()) return recentBlock.take(limit).trimEnd()
        val chosen = ArrayList<String>()
        var used = 0
        for (line in relatedLines) {
            val sep = if (chosen.isEmpty()) 0 else 1
            if (used + sep + line.length <= budgetForRelated) {
                chosen += line
                used += sep + line.length
            } else {
                val left = budgetForRelated - used - sep
                if (left >= 24) chosen += clip(line, left)
                break
            }
        }
        if (chosen.isEmpty()) return recentBlock.take(limit).trimEnd()
        return (RELATED_HEADER + "\n" + chosen.joinToString("\n") + "\n\n" + recentBlock).take(limit).trimEnd()
    }

    /**
     * 1.0.48 — 대화 기억 컨텍스트 한 번에 만들기 (순수 · 0ms · LLM 호출 없음).
     *  - 최근 8턴 원문 그대로 + 현재 질문 키워드로 찾은 관련 옛날 원문 최대 4개.
     */
    fun buildRawContext(
        question: String,
        turns: List<Pair<String, String>>,
        maxChars: Int = RAW_CONTEXT_MAX_CHARS,
    ): String {
        val (older, recent) = splitRecent(turns)
        val related = relatedOldTurns(older, question)
        return rawContextBlock(related, recent, maxChars)
    }
}
