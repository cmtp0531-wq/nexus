package com.nexus.agent.agent

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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

    /**
     * 1.0.61 — 발화 시각 표기: `[18:35 · 4시간 전]` / `[어제 22:10 · 1일 전]` / `[12-21 18:35 · 2일 전]`.
     * 같은 날이면 시각만, 어제면 `어제 HH:mm`, 그 이전이면 `MM-dd HH:mm` 에 경과 시간을 붙인다.
     * [timeMs] 가 0 이하(시각 정보 없음)면 빈 문자열을 돌려줘 기존 형식을 그대로 유지한다.
     */
    fun timeLabel(
        timeMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (timeMs <= 0L) return ""
        val t = Instant.ofEpochMilli(timeMs).atZone(zone)
        val n = Instant.ofEpochMilli(nowMs).atZone(zone)
        val hm = DateTimeFormatter.ofPattern("HH:mm").format(t)
        val clock = when (t.toLocalDate()) {
            n.toLocalDate() -> hm
            n.toLocalDate().minusDays(1) -> "어제 $hm"
            else -> DateTimeFormatter.ofPattern("MM-dd HH:mm").format(t)
        }
        val diff = (nowMs - timeMs).coerceAtLeast(0L)
        val ago = when {
            diff < 60_000L -> "방금"
            diff < 3_600_000L -> "${(diff / 60_000L).coerceAtLeast(1)}분 전"
            diff < 86_400_000L -> "${(diff / 3_600_000L).coerceAtLeast(1)}시간 전"
            else -> "${(diff / 86_400_000L).coerceAtLeast(1)}일 전"
        }
        return "[$clock · $ago]"
    }

    /** 한 턴을 `화자: 내용` 한 줄로 정리한다(공백 정리 + 최대 길이 제한).
     *  1.0.61 — [timeMs] 가 있으면 `화자 [18:35 · 4시간 전]: 내용` 처럼 발화 시각을 붙인다. */
    fun formatTurn(
        turn: Pair<String, String>,
        maxChars: Int = RECENT_TURN_MAX_CHARS,
        timeMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val who = turn.first.trim().ifEmpty { "사용자" }
        val clean = turn.second.replace(WS, " ").trim()
        val cut = clip(clean, maxChars.coerceAtLeast(8))
        val stamp = timeLabel(timeMs, nowMs, zone)
        return if (stamp.isEmpty()) "$who: $cut" else "$who $stamp: $cut"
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

    // ─────────── 1.0.48 — 롤링 요약 LLM 제거 · 최근 원문 + 로컬 키워드 검색(RAG) 원문 복원 ───────────

    /** 원문 그대로 유지하는 최근 대화 턴 수 (1.0.48: 5 → 8, 1.0.59: 8 → 24 — 12왕복) */
    const val RECENT_RAW_TURNS = 24
    /** 현재 질문의 키워드로 찾아 원문 그대로 복원하는 옛날 턴 최대 개수 */
    const val RELATED_OLD_MAX_TURNS = 4
    /** 1.0.59 — 시간·순서 회상 질문(그전에·아까·앞의 등)에서 앞·뒤 구간 주요 발화를 자동 복원하는 최대 턴 수 */
    const val RECALL_OLD_MAX_TURNS = 8
    /** 원문 그대로 유지하는 턴 하나의 최대 길이 (1.0.58: 600 → 1,500, 1.0.59: 최신 4턴 외 20턴은 1,000자) */
    const val RAW_TURN_MAX_CHARS = 1000
    /** 1.0.58 — 가장 최근 [LATEST_FULL_TURNS]턴은 이 길이까지 온전히 보존한다 */
    const val LATEST_TURN_MAX_CHARS = 2500
    /** 1.0.59 — 최대 [LATEST_TURN_MAX_CHARS]까지 온전히 보존하는 최신 턴 수 (1.0.58: 3 → 4) */
    const val LATEST_FULL_TURNS = 4
    /** 원문 컨텍스트 블록(더 이전 흐름 + 관련 옛날 원문 + 최근 24턴) 전체 최대 길이 (1.0.58: 12,000 → 30,000) */
    const val RAW_CONTEXT_MAX_CHARS = 30000
    /** 질문에서 뽑는 핵심 키워드 최대 개수 */
    const val MAX_KEYWORDS = 12
    /** 키워드로 복원한 옛날 대화 원문 섹션 머리글 */
    const val RELATED_HEADER = "[관련 이전 대화 원문]"
    /** 1.0.59 — 최근 24턴보다 더 오래된 옛날 대화 흐름을 시간순 1줄씩 압축한 섹션 머리글 */
    const val OLDER_OVERVIEW_HEADER = "[더 이전 대화 흐름]"
    /** 1.0.59 — 더 이전 대화 흐름 압축 최대 길이 */
    const val OLDER_OVERVIEW_MAX_CHARS = 1500
    /** 1.0.59 — 더 이전 대화 흐름 한 줄의 최대 길이 */
    const val OLDER_OVERVIEW_LINE_MAX_CHARS = 90

    /** 1.0.59 — 시간·순서를 되짚는 회상 질문 지시어 (키워드 매칭이 0건이어도 앞 대화를 복원한다) */
    private val RECALL_CUES = listOf(
        "그전", "그 전", "아까", "앞의", "앞에", "앞에서", "이전", "처음",
        "무슨 대화", "무슨 얘기", "무슨 이야기", "어떤 대화", "어떤 얘기", "어떤 이야기",
        "방금 전", "뭐 했", "뭘 했", "뭐 얘기", "뭘 얘기", "기억나", "기억 나",
    )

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

    /** 1.0.59 — "그전에", "아까", "앞의", "무슨 대화" 같은 시간·순서 회상 질문인지 판별 (순수 함수 · 0ms) */
    fun isRecallQuestion(question: String): Boolean {
        val q = question.trim().lowercase()
        if (q.isEmpty()) return false
        return RECALL_CUES.any { q.contains(it) }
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
    ): List<Pair<String, String>> =
        relatedOldIndices(older, question, maxTurns).map { older[it] }

    /** 1.0.61 — relatedOldTurns 와 같은 기준으로 고른 턴의 [older] 인덱스 (시각을 함께 옮기기 위해 분리). */
    private fun relatedOldIndices(
        older: List<Pair<String, String>>,
        question: String,
        maxTurns: Int = RELATED_OLD_MAX_TURNS,
    ): List<Int> {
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
            .map { it.first }
    }

    /**
     * 1.0.59 — 최근 24턴([RECENT_RAW_TURNS])보다 더 오래된 옛날 턴 [older] 의 핵심 주제를
     * 시간순 1줄씩 모아 `[더 이전 대화 흐름]` 으로 압축한다 (최대 [maxChars] ≈ 1,500자).
     *  - 대화가 길어 recent 24턴 밖으로 밀려난 앞 대화를 "그전엔 대화가 없었다"며 잃지 않게 한다.
     *  - 줄이 너무 많으면 앞·뒤를 고르게 샘플링해 세션 앞부분과 최근 흐름을 함께 남긴다.
     */
    fun olderOverviewBlock(
        older: List<Pair<String, String>>,
        maxChars: Int = OLDER_OVERVIEW_MAX_CHARS,
        times: List<Long> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (older.isEmpty()) return ""
        val limit = maxChars.coerceAtLeast(64)
        val rawLines = ArrayList<String>()
        for ((i, pair) in older.withIndex()) {
            val (whoRaw, text) = pair
            val clean = text.replace(WS, " ").trim()
            if (isOverviewNoise(clean)) continue
            val who = whoRaw.trim().ifEmpty { "사용자" }
            // 1.0.61 — 오래된 발화 한 줄에도 실제 시각·경과를 붙여 시간 선후를 알 수 있게 한다
            val stamp = timeLabel(times.getOrElse(i) { 0L }, nowMs, zone)
            val head = if (stamp.isEmpty()) "$who: " else "$who $stamp: "
            val line = "- $head" + clip(clean, OLDER_OVERVIEW_LINE_MAX_CHARS)
            if (rawLines.lastOrNull() == line) continue
            rawLines += line
        }
        if (rawLines.isEmpty()) return ""
        val budget = limit - OLDER_OVERVIEW_HEADER.length - 1
        val avg = (rawLines.sumOf { it.length + 1 } / rawLines.size).coerceAtLeast(24)
        val maxLines = (budget / avg).coerceAtLeast(2)
        val picked: List<String> = if (rawLines.size <= maxLines) rawLines else {
            (0 until maxLines).map { i ->
                val idx = if (maxLines <= 1) rawLines.lastIndex
                else (i.toLong() * (rawLines.size - 1) / (maxLines - 1)).toInt().coerceIn(0, rawLines.lastIndex)
                rawLines[idx]
            }.distinct()
        }
        return (OLDER_OVERVIEW_HEADER + "\n" + picked.joinToString("\n")).take(limit).trimEnd()
    }

    private fun isOverviewNoise(clean: String): Boolean {
        if (clean.length < 2) return true
        val t = clean.trimEnd('.', '!', '?', '~', '…')
        if (t.lowercase() in TRIVIAL_EXACT) return true
        if ((t.startsWith("안녕하세요") || t.startsWith("안녕,")) && t.length < 45) return true
        if (t.contains("무엇을 할까요") || t.contains("도와드릴까요") || t.contains("도와줄까")) return true
        if (t.contains("말하거나 입력해 주세요")) return true
        return false
    }

    /**
     * 1.0.59 — 회상 질문에서 [older] 의 앞 구간과 뒤 구간 주요 발화를 자동 복원한다.
     * 키워드 매칭이 0건이어도 "그전에·아까·앞의" 질문에 앞 대화가 사라지지 않게 한다.
     */
    fun recallOldTurns(
        older: List<Pair<String, String>>,
        maxTurns: Int = RECALL_OLD_MAX_TURNS,
    ): List<Pair<String, String>> =
        recallOldIndices(older, maxTurns).map { older[it] }

    /** 1.0.61 — recallOldTurns 와 같은 기준으로 고른 턴의 [older] 인덱스 (시각을 함께 옮기기 위해 분리). */
    private fun recallOldIndices(
        older: List<Pair<String, String>>,
        maxTurns: Int = RECALL_OLD_MAX_TURNS,
    ): List<Int> {
        if (older.isEmpty()) return emptyList()
        val limit = maxTurns.coerceAtLeast(2)
        val meaningful = older.withIndex().filter { !isTrivial(it.value.second) }
        if (meaningful.isEmpty()) return emptyList()
        val headCount = (limit / 2).coerceAtLeast(1)
        val tailCount = (limit - headCount).coerceAtLeast(1)
        val picked = sortedSetOf<Int>()
        meaningful.take(headCount).forEach { picked += it.index }
        meaningful.takeLast(tailCount).forEach { picked += it.index }
        return picked.toList()
    }

    /**
     * 1.0.58 — LlmRequest.historyTurns 로 넘길 최근 턴 목록 (first = "user"/"assistant", second = 원문).
     * 1.0.59 — 기본 [RECENT_RAW_TURNS]=24턴(12왕복): 최신 4턴은 [LATEST_TURN_MAX_CHARS]=2,500자까지,
     *          나머지 20턴은 [RAW_TURN_MAX_CHARS]=1,000자까지 보존한다.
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
     * 1.0.59 — `[더 이전 대화 흐름]` 압축 블록은 `[최근 대화]` 앞에 있으므로 함께 항상 보존된다.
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
     * 1.0.59 — `[더 이전 대화 흐름]`(있으면 맨 앞) + 관련 옛날 원문 + 최근 24턴(최신 4턴 2,500자·나머지 20턴 1,000자),
     *          전체 최대 30,000자.
     */
    fun rawContextBlock(
        relatedOld: List<Pair<String, String>>,
        recentTurns: List<Pair<String, String>>,
        maxChars: Int = RAW_CONTEXT_MAX_CHARS,
        overview: String = "",
        relatedTimes: List<Long> = emptyList(),
        recentTimes: List<Long> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val limit = maxChars.coerceAtLeast(128)
        val recent = recentTurns.takeLast(RECENT_RAW_TURNS)
        val recentCut = recentTurns.size - recent.size
        val recentLines = recent.mapIndexed { idx, turn ->
            val fromEnd = recent.size - idx
            val cap = if (fromEnd <= LATEST_FULL_TURNS) LATEST_TURN_MAX_CHARS else RAW_TURN_MAX_CHARS
            // 1.0.61 — 각 줄에 발화 시각([18:35 · 4시간 전])을 붙여 AI 가 사건 선후를 구분하게 한다
            formatTurn(turn, cap, recentTimes.getOrElse(recentCut + idx) { 0L }, nowMs, zone)
        }
        val relatedLines = relatedOld.take(RELATED_OLD_MAX_TURNS + RECALL_OLD_MAX_TURNS)
            .mapIndexed { idx, turn -> formatTurn(turn, RAW_TURN_MAX_CHARS, relatedTimes.getOrElse(idx) { 0L }, nowMs, zone) }
        val overviewText = overview.trim().take(OLDER_OVERVIEW_MAX_CHARS)
        if (recentLines.isEmpty() && relatedLines.isEmpty() && overviewText.isEmpty()) return ""
        val sb = StringBuilder()
        if (overviewText.isNotEmpty()) sb.append(overviewText).append("\n\n")
        if (relatedLines.isNotEmpty() && limit - sb.length > RELATED_HEADER.length + 24) {
            val head = RELATED_HEADER + "\n"
            val budget = limit - sb.length
            // 최근 대화 몫을 절반 정도 남겨 둔 뒤 관련 옛날 원문을 채운다
            val recentNeed = minOf(recentLines.sumOf { it.length + 1 }, budget / 2)
            val relatedCap = (budget - recentNeed).coerceAtLeast(head.length + 24)
            val chosen = ArrayList<String>()
            var used = head.length
            for (line in relatedLines) {
                val sep = if (chosen.isEmpty()) 0 else 1
                if (used + sep + line.length <= relatedCap) {
                    chosen += line
                    used += sep + line.length
                } else {
                    val left = relatedCap - used - sep
                    if (left >= 24) chosen += clip(line, left)
                    break
                }
            }
            if (chosen.isNotEmpty()) sb.append(head).append(chosen.joinToString("\n")).append("\n\n")
        }
        val remaining = limit - sb.length
        if (recentLines.isNotEmpty() && remaining > RECENT_HEADER.length + 8) {
            val head = RECENT_HEADER + "\n"
            val budget = remaining - head.length
            val chosen = ArrayDeque<String>()
            var used = 0
            for (line in recentLines.asReversed()) {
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
            if (chosen.isNotEmpty()) sb.append(head).append(chosen.joinToString("\n"))
        }
        return sb.toString().take(limit).trimEnd()
    }

    /**
     * 1.0.48 — 대화 기억 컨텍스트 한 번에 만들기 (순수 · 0ms · LLM 호출 없음).
     *  - 최근 24턴 원문 그대로 + 현재 질문 키워드로 찾은 관련 옛날 원문 최대 4개.
     * 1.0.59 — 최근 24턴보다 오래된 턴이 있으면 `[더 이전 대화 흐름]` 압축을 항상 넣고,
     *          시간·순서 회상 질문(그전에·아까·앞의·무슨 대화 등)이면 키워드 매칭이 0건이어도
     *          옛날 턴 앞·뒤 구간 주요 발화를 자동 복원한다.
     */
    fun buildRawContext(
        question: String,
        turns: List<Pair<String, String>>,
        maxChars: Int = RAW_CONTEXT_MAX_CHARS,
        times: List<Long> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val (older, recent) = splitRecent(turns)
        val cut = turns.size - recent.size
        val olderTimes = if (times.isNotEmpty()) times.take(cut) else emptyList()
        val recentTimes = if (times.isNotEmpty()) times.drop(cut) else emptyList()
        val keywordIdx = relatedOldIndices(older, question)
        val relatedIdx = if (older.isNotEmpty() && isRecallQuestion(question)) {
            (keywordIdx + recallOldIndices(older)).distinct().sorted()
        } else keywordIdx
        val related = relatedIdx.map { older[it] }
        val relatedTimes = relatedIdx.map { olderTimes.getOrElse(it) { 0L } }
        val overview = olderOverviewBlock(older, OLDER_OVERVIEW_MAX_CHARS, olderTimes, nowMs, zone)
        return rawContextBlock(related, recent, maxChars, overview, relatedTimes, recentTimes, nowMs, zone)
    }

    // ─────────── 1.0.61 — 선톡(먼저 말 걸기)용 최근 대화 맥락 ───────────

    /** 1.0.61 — 선톡 판단에 넘기는 최근 대화 턴 수 (마지막 2~3턴의 완료·전환 상태가 잘 보이도록 6~8턴) */
    const val PROACTIVE_TURNS = 8

    /**
     * 1.0.61 — 선톡(ProactiveChat)에 넘길 최근 [PROACTIVE_TURNS]턴을 시간순으로, 각 줄에
     * `[18:35 · 4시간 전]` 같은 발화 시각을 붙여 만든다. 마지막 줄이 지금의 최신 상태다.
     */
    fun proactiveContext(
        turns: List<Pair<String, String>>,
        times: List<Long> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val recent = turns.takeLast(PROACTIVE_TURNS)
        val cut = turns.size - recent.size
        return recent.mapIndexed { idx, turn ->
            formatTurn(turn, RECENT_TURN_MAX_CHARS, times.getOrElse(cut + idx) { 0L }, nowMs, zone)
        }.joinToString("\n")
    }
}
