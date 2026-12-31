package com.nexus.agent.agent

import com.nexus.agent.ai.FileOrganizeIntent

/**
 * 1.0.100 — 채팅 AI ↔ 화면 조작 AI 협동·위임 구조 (순수 Kotlin · Android 의존 없음 · 단위 테스트 대상).
 *
 *  사용자 제보 (2026-12-31 11:16 스크린샷 · NOX 1.0.99): `"계속"` → `"어"` 라고 했더니 일반 채팅 AI 가
 *   `"바로 내 파일 앱 열어서 다운로드 폴더부터 직접 정리할게."` · `"내부 저장소 스캔해서 카테고리별로 싹 분류하고 이름도 바꿀게."` ·
 *   `"내 파일 앱 열어서 다운로드 폴더 안의 파일들 지금 바로 분류하고 있어."` · `"정리 끝나는 대로 다시 보고할게."`
 *   처럼 **말로만 약속**하고 조작 AI(runDevice)를 전혀 호출하지 않았다.
 *   사용자 지적: "아니 봐봐 말만한다고. 화면 조작 ai한테 뭘해야하는지 말해주고 협동하게 해야지"
 *
 *  세 겹으로 막는다.
 *   ① 명시적 위임 프로토콜 — 채팅 AI 가 답 끝에 `[[RUN_DEVICE: 구체적인 목표]]` 태그를 붙이면 [extract] 가 태그를 떼어
 *      깔끔한 [Extracted.displayText] 와 조작 AI 에게 넘길 [Extracted.goal] 로 나눈다. AgentEngine.runChat 이 곧바로 runDevice(goal) 를 실행한다.
 *   ② 빈 약속 자동 가로채기(2차 안전망) — 모델이 태그를 빼먹어도 [detectUnfulfilledPromise] 가
 *      "바로 ~ 열어서 ~할게" · "지금 바로 ~ 분류하고 있어" · "정리 시작할게" · "끝나는 대로 ~ 보고할게" 같은
 *      기기/파일 작업 착수·진행 약속을 감지하고, [buildGoalFromContext] 가 직전 사용자 요청과 약속 내용을 합쳐 실행 가능한 목표 문장을 만든다.
 *   ③ 짧은 계속/확인 발화 맥락 이어받기 — [isContinuation] 이 `"계속"` · `"어"` · `"응"` · `"ㅇㅇ"` · `"그래"` · `"진행해"` · `"해줘"` 를 알아보고,
 *      [resolveContinuationGoal] 이 최근 대화(최대 8개)에 남은 미완료 기기/파일 작업이나 AI 의 실행 약속을 조작 AI 용 구체적 목표로 복원한다.
 *      (단순 잡담 뒤의 `"어"` 는 null — 조작 AI 로 오발동하지 않는다.)
 */
object DeviceHandoff {

    /** 채팅 AI 가 조작 AI 에게 넘기는 명시적 위임 태그 머리 */
    const val TAG_HEAD = "[[RUN_DEVICE:"

    /** 태그 안에 목표만 있고 보여 줄 본문이 없을 때 대신 보여 주는 한마디 */
    const val FALLBACK_DISPLAY = "화면 조작 AI에게 맡겨서 지금 바로 처리할게."

    /** 최근 대화를 살펴보는 최대 턴 수 (사용자·AI 메시지 합산) */
    const val CONTEXT_WINDOW = 8

    /** 목표 문장에 붙이는 실행 지시 (조작 AI 가 말로만 끝내지 않고 도구를 쓰도록) */
    const val GOAL_SUFFIX = "지금 이 기기에서 도구(화면 조작·파일 도구 등)로 바로 실행하고, 실제로 한 일만 보고해."

    /** 위임 결과 — [displayText] 는 사용자에게 보여 줄 본문, [goal] 은 조작 AI(runDevice)에게 넘길 목표(없으면 빈 문자열) */
    data class Extracted(val displayText: String, val goal: String) {
        val hasGoal: Boolean get() = goal.isNotBlank()
    }

    /** `[[RUN_DEVICE: …]]` — 대소문자 · 공백 · 줄바꿈 · 콜론(:/：) · 대괄호 한 겹 변형까지 허용 */
    private val tagRe = Regex("""(?is)\[\[?\s*RUN[\s_\-]*DEVICE\s*[:：]\s*(.*?)\s*\]\]?""")

    /** 닫히기 전에 끊긴 태그 머리 `[[RUN_DEVICE: …` */
    private val unclosedRe = Regex("""(?is)\[\[?\s*RUN[\s_\-]*DEVICE\s*[:：].*$""")

    private val wsRe = Regex("\\s+")

    // ─────────── ① 명시적 위임 프로토콜 ───────────

    /**
     * 채팅 AI 답변에서 `[[RUN_DEVICE: 목표]]` 태그를 뽑아 낸다.
     *  - 태그가 있으면 본문에서 태그를 깔끔하게 지운 [Extracted.displayText] 와 태그 안의 목표 [Extracted.goal] 을 돌려준다.
     *  - 태그가 여러 개면 `" / "` 로 이어 붙이고, 태그가 없으면 goal 은 빈 문자열이다.
     *  - 태그만 있고 본문이 없으면 [FALLBACK_DISPLAY] 를 보여 줄 본문으로 쓴다.
     */
    fun extract(replyText: String): Extracted {
        val raw = replyText.trim()
        if (raw.isEmpty()) return Extracted(raw, "")
        val goals = ArrayList<String>()
        for (m in tagRe.findAll(raw)) {
            val g = m.groupValues[1].replace(wsRe, " ").trim().trim('"', '\'', '“', '”', '「', '」').trim()
            if (g.isNotEmpty() && g !in goals) goals += g
        }
        if (goals.isEmpty()) {
            // 태그가 닫히기 전에 끊긴 경우에도 본문에 태그 조각을 남기지 않는다 (goal 은 없다)
            val rest = stripUnclosed(raw).trim()
            return Extracted(rest, "")
        }
        var display = tagRe.replace(raw, " ")
        display = stripUnclosed(display)
        display = display.replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
        if (display.trim('.', ',', '~', '!', '?', '…', ' ', '\n', '\t').isEmpty()) display = FALLBACK_DISPLAY
        return Extracted(display, goals.joinToString(" / "))
    }

    private fun stripUnclosed(text: String): String {
        val m = unclosedRe.find(text) ?: return text
        return text.substring(0, m.range.first)
    }

    /**
     * 스트리밍 중 화면에 보이는 조각에서 위임 태그(완성·진행 중 조각 포함)를 지운다.
     * 모델이 `[[RUN_DEVICE: …]]` 를 치는 동안 태그 글자가 말풍선에 잠깐 비치지 않게 한다.
     */
    fun stripStreaming(text: String): String {
        if (text.isEmpty()) return text
        var out = tagRe.replace(text, " ")
        val unclosed = unclosedRe.find(out)
        if (unclosed != null) out = out.substring(0, unclosed.range.first)
        // 아직 `[[RUN_DEV` · `[[` 처럼 머리만 친 조각도 잘라 낸다 (겹친 대괄호까지 반복해서 확인)
        while (true) {
            var cut = out.length
            var idx = out.lastIndexOf('[')
            while (idx >= 0) {
                val tail = out.substring(idx).uppercase().replace(" ", "").replace("\t", "")
                if (tail.isNotEmpty() && TAG_HEAD.startsWith(tail)) { cut = idx; break }
                idx = out.lastIndexOf('[', idx - 1)
            }
            if (cut == out.length) break
            out = out.substring(0, cut)
        }
        return out.trimEnd()
    }

    /** runChat 시스템 프롬프트에 붙이는 위임 지침 */
    fun systemGuide(): String =
        "# 화면 조작 AI 협동 위임 (RUN_DEVICE)\n" +
            "- 너는 말을 담당하는 채팅 AI다. 이 기기의 화면·앱·파일을 실제로 조작하는 별도의 '화면 조작 AI'(도구 실행 루프)가 있다.\n" +
            "- 기기 조작·앱 실행·파일 정리·설정 변경·화면 확인이 필요한 요청이거나, 직전 미완료 작업의 계속·승인(\"계속\"·\"어\"·\"응\"·\"진행해\")이면 \"~할게\", \"보고할게\" 같은 빈 약속으로 끝내지 마라. 반드시 사용자에게 보여 줄 짧은 한마디 끝에 아래 형식의 태그를 붙여 화면 조작 AI에게 넘겨라.\n" +
            "  [[RUN_DEVICE: 조작 AI가 지금 바로 실행할 구체적인 목표]]\n" +
            "  예: \"바로 파일 정리 시작할게. [[RUN_DEVICE: 내부 저장소 파일 목록을 확인하고 문서·이미지·동영상 등 카테고리별 폴더로 분류한 뒤 파일 이름도 바꿔서 정리해]]\"\n" +
            "- 태그 안에는 무엇을·어디서·어떻게 할지 구체적으로 적어라(예: 다운로드 폴더 먼저 스캔 → 카테고리별 폴더로 이동 → 이름 변경). 태그는 사용자에게 보이지 않는다.\n" +
            "- 질문·잡담·설명·글쓰기·코딩처럼 실제 기기 조작이 필요 없는 답에는 절대 태그를 붙이지 마라.\n" +
            "- 태그를 붙였다면 그 일은 화면 조작 AI가 실제로 실행한다. 태그 없이 \"~할게\"라고만 말하고 끝내지 마라."

    // ─────────── ② 빈 약속 자동 가로채기 ───────────

    /** 기기·파일 작업을 가리키는 낱말 (저장소·앱·화면·설정·파일 동작 등) */
    private val deviceRefRe = Regex(
        "파일|폴더|다운로드|내부\\s*저장소|저장소|스캔|분류|카테고리|정리|정돈|묶어|묶고|앱|화면|설정|갤러리|사진첩|아이콘|홈\\s*화면|클립보드|알림|" +
            "와이파이|블루투스|밝기|볼륨|알람|타이머|연락처|문자|카톡|유튜브|크롬|플레이\\s*스토어|설치|삭제|지워|지울|이동|옮기|옮겨|" +
            "이름|리네임|rename|음악|노래|재생|캡처|스크린샷|전화|일정|배터리|방해\\s*금지|손전등"
    )

    /** 과거 완료 보고 (이미 실제로 한 일) */
    private val doneRe = Regex(
        "(?:했어|했어요|했습니다|했음|해\\s*놨어|해\\s*놓았|해\\s*뒀어|해\\s*두었|완료했|완료됐|끝냈|끝났|다\\s*됐|옮겼|바꿨어|바꿨습니다|바꿨음|" +
            "지웠|삭제했|만들었|생성했|정리했|분류했|스캔했|처리했|실행했|성공했|보고했|보냈어|저장했|설치했|열었|켰어|껐어)"
    )

    /** 완료 보고 뒤에 이어지는 "추가 작업" 신호 — 이게 있으면 완료 보고가 아니라 새 약속이다 */
    private val moreWorkRe = Regex("이제|다음|또\\s|추가|남은|남아|이어서|계속|아직|그리고\\s*나서")

    /** 설명·질문·추천을 바라는 말 — 실행 약속이 아니다 */
    private val explainRe = Regex("어떻게|뭐야|뭔가요|뭐예요|무엇|알려\\s*줘|추천\\s*해|추천해|방법|가르쳐|궁금")

    /** 남의 말을 인용한 과거 표현 — 실행 약속이 아니다 */
    private val quotedRe = Regex("했잖|라고\\s*했|겠다고|할게라고")

    /** 진행형·약속 어미 — "하고 있어" · "하는 중" · "중이야" */
    private val progressRe = Regex(
        "(?:하고\\s*있(?:어|어요|습니다|다|음)|하는\\s*중(?:이야|이에요|입니다|이었다)?|중이야|중이에요|중입니다|" +
            "진행\\s*중|진행하고\\s*있|처리\\s*중|분류\\s*중|정리\\s*중|스캔\\s*중|착수했|시작했)"
    )

    /** 미래 약속 어미 — "할게" · "하겠어" · "줄게" · "볼게" · "할 테니까" · "할 거야" · "하려고" */
    private val promiseRe = Regex(
        "(?:할게|할께|하겠어|하겠어요|하겠습니다|하겠|할\\s*테니까|할테니|할\\s*거야|할\\s*거예요|할\\s*예정|하려고|하려는\\s*중|" +
            "줄게|줄게요|드릴게|드릴게요|볼게|볼게요|놓을게|둘게|둘게요|" +
            "시작할게|시작해\\s*볼게|시작하겠|보고할게|보고할게요|보고\\s*드릴게|알려줄게|알려\\s*드릴게)"
    )

    /** `(으)ㄹ게` 어미의 받침 ㄹ 이 아닌 흔한 부사(길게·짧게·높게·낮게·크게·작게·세게)를 거르기 위한 첫 글자 */
    private val adverbStems = setOf('길', '짧', '높', '낮', '크', '작', '세')

    /** 약속·진행 표현이 하나라도 있는가 (동사 어간 + ㄹ 받침 + 게: 바꿀게 · 옮길게 · 만들게 · 지울게 · 고칠게 · 열게 · 켤게 · 끌게 포함) */
    fun hasPromise(text: String): Boolean {
        if (text.isBlank()) return false
        if (promiseRe.containsMatchIn(text)) return true
        if (progressRe.containsMatchIn(text)) return true
        for (m in Regex("([가-힣])게").findAll(text)) {
            val ch = m.groupValues[1][0]
            if (ch in adverbStems) continue
            // 한글 음절 = 0xAC00 + (초성*21 + 중성)*28 + 종성 → 종성 ㄹ = 8
            if ((ch.code - 0xAC00) % 28 == 8) return true
        }
        return false
    }

    /** 과거 완료 보고인가 (약속 표현이 없고 완료 표현만 있음) */
    fun isDoneReport(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (!doneRe.containsMatchIn(t)) return false
        // 완료 보고 뒤에 새 작업을 약속("이제 ~할게")하면 완료 보고만이 아니다
        return !(hasPromise(t) && moreWorkRe.containsMatchIn(t))
    }

    /**
     * 모델이 `[[RUN_DEVICE: …]]` 태그를 빼먹었을 때, **실제 기기/파일 작업을 지금 착수·진행하겠다는 약속**만 골라낸다.
     *  - "바로 내 파일 앱 열어서 다운로드 폴더부터 직접 정리할게." → true
     *  - "내부 저장소 스캔해서 카테고리별로 싹 분류하고 이름도 바꿀게." → true
     *  - "내 파일 앱 열어서 다운로드 폴더 안의 파일들 지금 바로 분류하고 있어." → true
     *  - "정리 끝나는 대로 다시 보고할게." → true
     *  - 질문("파일 정리 어떻게 해?") · 일반 설명 · 과거 완료 보고("다 정리했어") · 잡담은 false.
     */
    fun detectUnfulfilledPromise(replyText: String): Boolean {
        val t = replyText.trim()
        if (t.isEmpty()) return false
        // 질문은 실행 약속이 아니다
        if (t.endsWith("?") || t.endsWith("？")) return false
        if (explainRe.containsMatchIn(t)) return false
        if (quotedRe.containsMatchIn(t)) return false
        // 기기·파일 작업을 가리키는 낱말이 있어야 한다
        if (!deviceRefRe.containsMatchIn(t)) return false
        // 약속·진행 표현이 있어야 한다 ("~할게" · "~하고 있어" · "바꿀게" …)
        if (!hasPromise(t)) return false
        // 과거 완료 보고만 남긴 경우는 제외 (완료 보고 뒤 "이제 ~할게"처럼 새 작업을 약속하면 유지)
        if (doneRe.containsMatchIn(t) && !moreWorkRe.containsMatchIn(t)) return false
        return true
    }

    private fun cleanOneLine(text: String): String =
        text.replace(Regex("[\\[\\]]\\s*\\[\\[?\\s*RUN[\\s_\\-]*DEVICE\\s*[:：]"), " ")
            .replace(wsRe, " ").trim().trim('"', '\'')

    /**
     * 약속 문장과 직전 사용자 요청을 합쳐 **조작 AI 가 바로 실행할 수 있는 구체적 목표 문장**을 만든다.
     *  - [userMessage] 가 기기/파일 요청이면 그것을, 아니면 [recentMessages] 에서 가장 최근의 기기/파일 요청을 원래 요청으로 삼는다.
     *  - AI 가 약속한 내용([replyText])을 `[채팅 AI가 약속한 내용]` 으로 함께 붙이고, 말로만 끝내지 않도록 [GOAL_SUFFIX] 를 붙인다.
     */
    fun buildGoalFromContext(
        userMessage: String,
        replyText: String,
        recentMessages: List<Pair<String, String>> = emptyList(),
    ): String {
        val recent = recentMessages.takeLast(CONTEXT_WINDOW)
        val reply = extract(replyText)
        val promise = cleanOneLine(if (reply.hasGoal) reply.goal else reply.displayText.ifBlank { replyText })
        val user = userMessage.trim()
        val req = when {
            user.isNotEmpty() && !isContinuation(user) && isDeviceTask(user) -> user
            else -> recent.asReversed().firstOrNull { isUserSpeaker(it.first) && !isContinuation(it.second) && isDeviceTask(it.second) }?.second
                ?: recent.asReversed().firstOrNull { isUserSpeaker(it.first) && !isContinuation(it.second) && it.second.isNotBlank() }?.second
                ?: user.takeIf { it.isNotEmpty() && !isContinuation(it) }
                ?: ""
        }
        val reqClean = cleanOneLine(req).take(300)
        if (reqClean.isBlank() && promise.isBlank()) return ""
        val sb = StringBuilder()
        if (reqClean.isNotBlank() && reqClean != promise) {
            sb.append(reqClean).append("\n[채팅 AI가 약속한 내용] ")
        }
        sb.append(promise.take(MAX_PROMISE_CHARS))
        return sb.append("\n→ ").append(GOAL_SUFFIX).toString()
    }

    const val MAX_PROMISE_CHARS = 260

    // ─────────── ③ 짧은 계속/확인 발화 맥락 이어받기 ───────────

    private fun normalize(text: String): String =
        text.lowercase().replace(Regex("[\\s.,!~?？…\"'“”‘’()\\[\\]]"), "")

    /** 그 자체로 "계속/확인"이 되는 한 마디 */
    private val continuationTokens: Set<String> = setOf(
        // 계속·재개
        "계속", "계속해", "계속해줘", "계속해주세요", "계속해봐", "계속해라", "계속진행", "계속진행해", "계속진행해줘", "계속할게",
        "이어서", "이어서해", "이어서해줘", "이어해", "이어해줘", "이어",
        "진행", "진행해", "진행해줘", "진행해주세요", "진행시켜", "진행시켜줘",
        "계속진행해주세요", "계속진행시켜", "계속진행시켜줘",
        "시작", "시작해", "시작해줘", "시작해주세요", "스타트",
        // 짧은 긍정·승인
        "어", "응", "ㅇㅇ", "ㅇ", "네", "예", "넵", "그래", "그럼", "그래그렇게해", "그렇게해", "그렇게해줘", "그대로해", "그대로해줘",
        "좋아", "좋아해줘", "좋은데", "콜", "ㅇㅋ", "오케이", "오키", "ok", "okay",
        // 재촉·실행
        "해줘", "해주세요", "해", "해봐", "해라", "해줄래", "해줄수있어", "빨리", "빨리해", "빨리해줘", "얼른", "얼른해", "얼른해줘",
        "당장해", "당장해줘", "ㄱㄱ", "ㄱ", "go", "continue",
    )

    /** "어 계속해" · "응 진행해" 처럼 앞에 붙는 승인 낱말 */
    private val ackTokens: Set<String> = setOf("어", "응", "ㅇㅇ", "ㅇ", "네", "예", "넵", "그래", "그럼", "좋아", "ㅇㅋ", "오케이", "오키", "콜", "ok", "okay")

    /** 뒤에 붙는 재개 낱말 */
    private val continueTokens: Set<String> = setOf(
        "계속", "계속해", "계속해줘", "계속해주세요", "계속진행", "계속진행해", "진행", "진행해", "진행해줘", "해줘", "해", "해봐",
        "시작", "시작해", "시작해줘", "이어서", "이어서해", "이어", "ㄱㄱ", "go", "continue", "빨리", "빨리해", "얼른", "얼른해",
    )

    /**
     * 짧은 계속/확인 발화인가 — `"계속"` · `"어"` · `"응"` · `"ㅇㅇ"` · `"그래"` · `"진행해"` · `"해줘"` 등.
     * 앞뒤 공백·문장부호는 무시하고, 질문(`?`)은 계속 발화로 보지 않는다. `"어떻게"` · `"어디"` 같은 낱말은 false.
     */
    fun isContinuation(text: String): Boolean {
        val raw = text.trim()
        if (raw.isEmpty() || raw.length > 24) return false
        if (raw.endsWith("?") || raw.endsWith("？")) return false
        val norm = normalize(raw)
        if (norm.isEmpty()) return false
        if (norm in continuationTokens) return true
        val parts = raw.split(Regex("\\s+")).map { normalize(it) }.filter { it.isNotEmpty() }
        if (parts.size in 2..3) {
            val lead = parts.dropLast(1)
            val last = parts.last()
            if (lead.all { it in ackTokens || it in continueTokens } && (last in continueTokens || last in ackTokens)) return true
        }
        return false
    }

    private fun isUserSpeaker(who: String): Boolean {
        val w = who.trim()
        return w == "사용자" || w.equals("user", true) || w == "나" || w.equals("me", true)
    }

    /** 기기·파일 작업 요청인가 — 파일 정리 의도이거나 기기 낱말 + 동작 낱말이 함께 있다 */
    private val actionRe = Regex(
        "정리|분류|스캔|열어|열어줘|켜|꺼|틀어|재생|옮기|옮겨|바꾸|바꿔|만들|설정|확인|보여|찾아|지워|삭제|설치|실행|보내|입력|눌러|캡처|다운|정돈|묶|정렬|리네임|rename|이동|추가|읽어"
    )

    fun isDeviceTask(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        if (FileOrganizeIntent.isRequest(t)) return true
        if (t.endsWith("?") || t.endsWith("？")) return false
        return deviceRefRe.containsMatchIn(t) && actionRe.containsMatchIn(t)
    }

    /** AI 발화가 기기/파일 작업을 실행하겠다는 약속인가 (명시적 태그 포함) */
    private fun looksLikeDevicePromise(text: String): Boolean {
        if (text.isBlank()) return false
        if (extract(text).hasGoal) return true
        return detectUnfulfilledPromise(text)
    }

    private data class Pending(val request: String, val promise: String)

    private fun pendingWork(recentMessages: List<Pair<String, String>>): Pending? {
        val recent = recentMessages.takeLast(CONTEXT_WINDOW)
        if (recent.isEmpty()) return null
        var request = ""
        var requestIdx = -1
        for (i in recent.indices.reversed()) {
            val (who, text) = recent[i]
            if (!isUserSpeaker(who)) continue
            val t = text.trim()
            if (t.isEmpty() || isContinuation(t)) continue
            if (isDeviceTask(t)) { request = t; requestIdx = i; break }
        }
        var promise = ""
        var promiseIdx = -1
        for (i in recent.indices.reversed()) {
            val (who, text) = recent[i]
            if (isUserSpeaker(who)) continue
            if (looksLikeDevicePromise(text)) { promise = text.trim(); promiseIdx = i; break }
        }
        // 그 뒤에 AI 의 완료 보고가 있으면 이미 끝난 작업이다
        if (promiseIdx >= 0 && recent.subList(promiseIdx + 1, recent.size).any { !isUserSpeaker(it.first) && isDoneReport(it.second) }) {
            promise = ""; promiseIdx = -1
        }
        if (requestIdx >= 0 && recent.subList(requestIdx + 1, recent.size).any { !isUserSpeaker(it.first) && isDoneReport(it.second) }) {
            request = ""; requestIdx = -1
        }
        if (request.isBlank() && promise.isBlank()) return null
        // AI 약속이 사용자 요청보다 앞선 옛 화제라면 약속만으로 이어 가지 않는다
        if (promiseIdx >= 0 && requestIdx >= 0 && promiseIdx < requestIdx) promise = ""
        return Pending(request, promise)
    }

    /** 최근 대화에 미완료 기기/파일 작업(요청 또는 AI 실행 약속)이 남아 있는가 */
    fun hasPendingDeviceWork(recentMessages: List<Pair<String, String>>): Boolean = pendingWork(recentMessages) != null

    /**
     * 1.0.101 — 최근 8개 메시지에 파일 정리·분류·이동 맥락이 남아 있는가 (완료 보고 뒤라도 true).
     *  - 사용자 요청("파일 정리해줘" · "카테고리별로 묶어서 정리해줘")뿐 아니라 AI 의 정리 완료 보고
     *    ("Apps 폴더: NEXUS-19.apk 등 앱 설치 파일 이동 완료", "Study_Videos 폴더: 공부 관련 영상 파일 분류 완료")도 포함한다.
     *  - 파일 정리 직후의 "코딩이면 무조건 넣어" · "개발한 거잖아 넣어" 같은 후속 재분류 명령을 파일 이동(runDevice)으로 잇는 데 쓴다.
     */
    fun hasRecentFileWork(recentMessages: List<Pair<String, String>>): Boolean {
        val recent = recentMessages.takeLast(CONTEXT_WINDOW)
        return recent.any { (_, text) ->
            text.isNotBlank() && (FileOrganizeIntent.isRequest(text) || FileOrganizeIntent.hasFileWorkContext(text))
        }
    }

    /**
     * 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령을 조작 AI(runDevice)에게 넘길 구체적 목표 문장으로 만든다.
     *  - 사용자 발화("아니 저거 넥서스 다 개발한거잖아 일단 코딩이면 무조건 넣어")를 그대로 두고,
     *    직전 파일 정리 맥락(요청 또는 완료 보고)을 `[직전 파일 정리 맥락]` 으로 붙여 어느 파일을 어디로 옮길지 알 수 있게 한다.
     */
    fun buildFileFollowUpGoal(userMessage: String, recentMessages: List<Pair<String, String>>): String {
        val recent = recentMessages.takeLast(CONTEXT_WINDOW)
        val ctx = recent.asReversed()
            .firstOrNull { (_, text) -> text.isNotBlank() && (FileOrganizeIntent.isRequest(text) || FileOrganizeIntent.hasFileWorkContext(text)) }
            ?.second.orEmpty()
        val sb = StringBuilder(cleanOneLine(userMessage).take(300))
        if (ctx.isNotBlank()) sb.append("\n[직전 파일 정리 맥락] ").append(cleanOneLine(ctx).take(MAX_PROMISE_CHARS))
        return sb.append("\n→ ").append(GOAL_SUFFIX).toString()
    }

    private fun composeGoal(request: String, promise: String): String {
        val req = cleanOneLine(request).take(300)
        val pro = cleanOneLine(promise).take(MAX_PROMISE_CHARS)
        if (req.isBlank() && pro.isBlank()) return ""
        val sb = StringBuilder()
        if (req.isNotBlank() && pro.isNotBlank() && req != pro) {
            sb.append(req).append("\n[채팅 AI가 약속한 내용] ").append(pro)
        } else {
            sb.append(req.ifBlank { pro })
        }
        return sb.append("\n→ ").append(GOAL_SUFFIX).toString()
    }

    /**
     * `"계속"` · `"어"` · `"응"` · `"ㅇㅇ"` · `"진행해"` 같은 확인/재개 한마디일 때,
     * 직전 대화(최근 8개)에 남은 미완료 기기/파일 작업이나 AI 의 실행 약속을 **조작 AI 가 바로 실행할 구체적 목표**로 복원한다.
     *  - 계속 발화가 아니거나, 직전이 단순 잡담이라 이어 갈 기기 작업이 없으면 null.
     */
    fun resolveContinuationGoal(userMessage: String, recentMessages: List<Pair<String, String>>): String? {
        if (!isContinuation(userMessage)) return null
        val pending = pendingWork(recentMessages) ?: return null
        val goal = composeGoal(pending.request, pending.promise)
        return goal.ifBlank { null }
    }
}
