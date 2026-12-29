package com.nexus.agent.agent

import com.nexus.agent.data.ChatSession

/**
 * 1.0.93 — 로컬 AI(소형 온디바이스 모델)의 빈 약속·시간대 앵무새 반복을 막는 순수 로직.
 *
 * 사용자 제보(2026-12-29): 로컬 AI(Gemma 4 E2B IT · litertlm)가 매 턴
 * "새벽이네. 늦게까지 하긴."만 반복하고 "바로 낼게 / 문제 준비 중이니까 기다려"라고
 * 예고만 한 채 실제 문제를 하나도 출력하지 않았다.
 *
 *  - [isDeferredEmptyPromise] : 사용자가 문제·요약·설명·작성 같은 실제 결과물을 요구했는데
 *    응답이 80자 이하면서 지연·예고 문구만 있고 실제 내용(번호 목록·문제·풀이·정답 등)이 없는지 판별.
 *  - [compactConversation] : 로컬 모델의 작은 입력 예산 안에서 직전 빈 약속 턴을 걸러 내고,
 *    짧은 후속 요청("ㅇ", "빨리 내라고") 뒤에서도 원래 사용자 요구가 분명히 보이게 압축한다.
 *  - [correctionPrompt] : 가드에 걸렸을 때 한 번만 다시 요청하는 보정 프롬프트.
 */
object LocalReplyGuard {
    const val MAX_EMPTY_PROMISE_CHARS = 80
    const val COMPACT_CONTEXT_MAX_CHARS = 760

    /** 예고만 하고 본론을 미루는 표현 (소문자 비교) */
    private val DEFERRED_PHRASES = listOf(
        "준비 중", "준비중", "바로 낼게", "곧 낼게", "내줄게", "내주지", "낼게",
        "기다려", "기다리", "곧 해줄게", "해줄게", "곧 할게", "잠시만", "조금만",
        "이따", "나중에", "곧 보여줄게", "보여줄게",
    )

    /** 실제 결과물이 들어 있을 법한 표시 (번호 목록·문제·정답·풀이·예시 등) */
    private val CONTENT_MARKERS = listOf(
        "문제", "정답", "답:", "답 :", "풀이", "해설", "예:", "예 :", "보기", "①", "②", "③", "④", "⑤",
        "1.", "2.", "3.", "4.", "5.", "1)", "2)", "3)", "- ", "• ", "* ",
    )

    /** 실제 결과물 자체를 가리키는 핵심 명사 — "빨리 내라고" 같은 재촉보다 원래 요구를 찾을 때 우선한다 */
    private val STRONG_DELIVERABLE_WORDS = listOf(
        "문제", "출제", "시험", "요약", "설명", "작성", "정리", "추천", "목록", "번역", "계산", "증명",
        "해설", "정답", "코드", "작문", "문장", "단어", "영어", "수학", "과학", "역사",
    )

    /** 실제 결과물을 요구하는 말 (문제 출제·요약·설명·작성 등) */
    private val DELIVERABLE_WORDS = STRONG_DELIVERABLE_WORDS + listOf(
        "써줘", "써 줘", "만들", "알려", "풀어", "답해", "답을", "내줘", "내 줘", "내라고", "보여줘",
        "말해줘", "해줘", "해 줘",
    )

    /** 짧은 후속/재촉 말 — 앞의 원래 요구를 이어받아야 하는 말 */
    private val CONTINUATION_WORDS = listOf(
        "ㅇ", "ㅇㅇ", "응", "어", "네", "예", "빨리", "내라고", "안내", "왜", "계속", "그래서",
        "그러면", "그럼", "해줘", "해 줘", "내줘", "내 줘", "더", "다시", "지금", "아니",
    )

    private val USER_LINE = Regex("^(?:사용자|나|user)(?:\\s*\\[[^\\]]*\\])?\\s*[:：]\\s*(.+)$", RegexOption.IGNORE_CASE)

    /** 대화 문맥에서 사용자가 실제로 말한 줄만 뽑는다. (형식: `사용자 [17:45 · 1분 전]: ...`) */
    fun userLines(conversation: String): List<String> =
        conversation.replace("\r", "\n").lineSequence()
            .map { it.trim() }
            .mapNotNull { line -> USER_LINE.find(line)?.groupValues?.getOrNull(1)?.trim() }
            .filter { it.isNotEmpty() }
            .toList()

    /** 80자 이하 + 예고/지연 표현 + 실제 내용 없음 → 빈 약속 */
    fun isDeferredPromiseText(reply: String): Boolean {
        val text = reply.trim()
        if (text.isEmpty() || text.length > MAX_EMPTY_PROMISE_CHARS) return false
        val lower = text.lowercase()
        if (DEFERRED_PHRASES.none { lower.contains(it) }) return false
        // 짧은 예고에도 실제 문제·목록이 이미 들어 있으면 빈 약속이 아니다
        val hasContent = CONTENT_MARKERS.any { lower.contains(it) } &&
            (Regex("(^|\\n)\\s*(\\d+[.)]|[-•*])\\s*\\S").containsMatchIn(text) || text.length >= 55)
        return !hasContent
    }

    /** 사용자가 실제 결과물(문제·요약·설명·작성 등)을 요구했는지 */
    fun wantsDeliverable(goal: String, conversation: String): Boolean {
        val users = userLines(conversation)
        val source = (users + goal).joinToString("\n").lowercase()
        if (DELIVERABLE_WORDS.any { source.contains(it) }) return true
        // "ㅇ", "빨리 내라고", "아니 왜 안내?" 같은 짧은 후속 말은 앞 대화의 요구를 이어받는다.
        // 사용자 줄에 원래 요구가 없더라도 대화 전체에 요구 단어가 있으면 이어지는 요청으로 본다.
        val g = goal.trim().lowercase()
        if (g.length <= 24 && CONTINUATION_WORDS.any { g.contains(it) }) {
            val all = (conversation + "\n" + goal).lowercase()
            return DELIVERABLE_WORDS.any { all.contains(it) }
        }
        return false
    }

    /**
     * 사용자가 실제 결과물을 요구했는데 응답이 80자 이하이면서
     * "준비 중 / 바로 낼게 / 기다려 / 해줄게" 같은 예고·지연 문구만 남긴 경우 true.
     */
    fun isDeferredEmptyPromise(goal: String, conversation: String, reply: String): Boolean =
        isDeferredPromiseText(reply) && wantsDeliverable(goal, conversation)

    /** 대화 문맥에서 사용자의 원래 핵심 요구를 찾는다 (가장 최근의 결과물 요구 우선). */
    fun originalRequest(conversation: String, goal: String = ""): String {
        val users = userLines(conversation)
        val candidates = (users + goal.trim()).filter { it.isNotBlank() }
        // "빨리 내라고", "ㅇ" 같은 재촉이 아니라 결과물 명사가 들어간 원래 요구를 우선 고른다.
        val strong = candidates.lastOrNull { line ->
            val l = line.lowercase()
            STRONG_DELIVERABLE_WORDS.any { l.contains(it) } && l.length >= 4
        }
        val substantive = strong ?: candidates.lastOrNull { line ->
            val l = line.lowercase()
            DELIVERABLE_WORDS.any { l.contains(it) } && l.length >= 4
        }
        return (substantive ?: candidates.lastOrNull().orEmpty()).trim().take(220)
    }

    /**
     * 로컬 모델에 넣을 짧은 대화 문맥.
     *  - 이전 어시스턴트의 빈 약속 턴("준비 중", "바로 낼게", "기다려")은 제거해 자기 반복을 막는다.
     *  - 최근 사용자·어시스턴트 턴은 짧게 유지하고, 원래 사용자 요구를 맨 끝에 다시 분명히 적는다.
     */
    fun compactConversation(prior: List<Pair<String, String>>, goal: String): String {
        val filtered = prior.filterNot { (who, text) ->
            who.trim() != "사용자" && isDeferredPromiseText(text)
        }.takeLast(6)
        val recent = filtered.joinToString("\n") { (who, text) ->
            val speaker = who.trim().ifEmpty { "사용자" }
            speaker + ": " + text.replace(Regex("\\s+"), " ").trim().take(180)
        }.takeLast(COMPACT_CONTEXT_MAX_CHARS - 260).trim()
        // 직전 대화에서 원래 요구를 찾는다. goal 자체가 짧은 후속 말일 때 특히 중요하다.
        val sourceConversation = prior.joinToString("\n") { (who, text) -> "${who.trim()}: $text" }
        val original = originalRequest(sourceConversation, goal)
        val lowerGoal = goal.trim().lowercase()
        val goalIsSubstantive = DELIVERABLE_WORDS.any { lowerGoal.contains(it) } && goal.trim().length >= 4
        val originalLine = if (original.isNotBlank() && !goalIsSubstantive) {
            "[사용자의 원래 요구] $original"
        } else ""
        return listOf(recent, originalLine).filter { it.isNotBlank() }.joinToString("\n")
    }

    /** 빈 약속 가드에 걸렸을 때 한 번만 다시 요청하는 보정 지침 */
    fun correctionPrompt(goal: String, conversation: String): String {
        val original = originalRequest(conversation, goal)
        return buildString {
            append("[지금 바로 출력]\n")
            if (original.isNotBlank()) append("사용자가 실제로 요구한 것: ").append(original).append("\n")
            append("방금 답변은 '준비 중·바로 낼게·기다려' 같은 예고만 하고 실제 내용을 내지 않았다.\n")
            append("시간대 인사나 예고 문구를 쓰지 말고, 지금 이 답변에서 실제 문제/내용을 처음부터 끝까지 바로 작성해 출력하라.\n")
            append("현재 사용자 말: ").append(goal.trim())
        }
    }

    const val RETRY_SYSTEM_NOTE =
        "지금은 예고가 아니라 실제 결과물을 출력할 차례다. '준비 중', '바로 낼게', '기다려', '해줄게' 같은 말은 쓰지 마라. " +
            "사용자의 원래 요구를 확인하고, 문제라면 번호를 붙인 실제 문제와 필요한 보기·정답을 지금 답변에 바로 써라."

    const val STILL_DEFERRED_MESSAGE =
        "로컬 모델이 실제 내용을 출력하지 못했어. 같은 요청을 한 번 더 보내 주면 지금 바로 다시 시도할게."
}

/**
 * 1.0.93 — 현재 대화방을 유지한 채 온라인 ↔ 로컬 AI 로 이어 가는 순수 전환 로직.
 *
 * 기존 `newLocalChat()` 처럼 새 방을 만들지 않고, 같은 방 ID·메시지 목록을 그대로 둔 채
 * `ChatSession.isLocalOnly` 만 바꾼다.
 */
object LocalChatSwitch {
    const val LOCAL_SYSTEM_MESSAGE = "이 대화를 로컬 AI로 이어갈게. 기존 대화 맥락 그대로 다음 메시지부터 로컬 AI가 답해."
    const val ONLINE_SYSTEM_MESSAGE = "이 대화를 온라인 AI로 이어갈게. 기존 대화 맥락 그대로 다음 메시지부터 온라인 모델이 답해."

    /** 같은 대화방(id·messages·제목·프로젝트·에이전트)을 유지하고 로컬 전용 여부만 바꾼다. */
    fun apply(session: ChatSession, enable: Boolean, now: Long): ChatSession =
        session.copy(isLocalOnly = enable, updatedAt = now)

    fun statusMessage(enable: Boolean): String = if (enable) LOCAL_SYSTEM_MESSAGE else ONLINE_SYSTEM_MESSAGE
}
