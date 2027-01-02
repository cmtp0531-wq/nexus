package com.nexus.agent.agent

/**
 * 1.0.96 — 작업 시작 시 성격 맞춤 빠른 첫 말풍선 (피클 스타일).
 *
 *  사용자 요청: "이럴때 빠른 ai로 알았어. 3d씬 만들고 영상녹화해줄게 말하고 피클처럼 무슨 작업 진행중 10:01초 지남 이런거."
 *
 *  1.0.115 — 사용자 지시: "빠른 ai가 말 글자수 누가 제한해 놔서 계속 끊겨. 제한 넣지마. 질문을 다시 되짚는 느낌이잖아"
 *  - **글자 수 상수(70자) 자르기/드롭 로직을 완전히 삭제**했다 — 어떤 길이의 착수 말도 버리지 않는다.
 *  - **토큰 64 족쇄 삭제** — [MAX_TOKENS] = 512 로 넉넉하게.
 *  - **타임아웃 900ms → [TIMEOUT_MS] 3000ms** — 말이 중간에 끊기지 않게 여유를 준다.
 *  - [sanitize] 는 첫 줄만 남기지 않고 **여러 줄·빈 줄을 그대로 보존**한다. 머리말·따옴표만 정리한다.
 *
 *  1.0.118 — "빠른 확인" 외계어·프롬프트 누출·반복 루프 차단
 *  - 사용자 제보(NOX 1.0.117 스크린샷): "다라 요청을 복창하고 동은 이 다나 없이 요청을 복창하고 ..."
 *    — 작은/빠른 모델이 프롬프트의 부정 지시(복창하지 마라, 제한을 두지 마라)를 그대로 삼켜 무한 반복했다.
 *  - [buildSystemPrompt] 에서 부정 지시·금지 단어를 전면 제거하고 짧고 긍정적인 지침만 남겼다.
 *  - [sanitize] 가 [DegenerateTextGuard] 를 통과하지 못하는 응답(외계어·프롬프트 누출·반복·미완결 토막)을 null 로 차단한다.
 *  - 온디바이스·로컬 초소형 모델(Gemma 4 E2B · litertlm)로 판별되면([isLocalModel]) 퇴화 응답을 안전 기본 문구([FALLBACK_ACK])로 대체한다(localSafe).
 */
object TaskQuickAck {

    const val ENABLED = true
    /** 이 시간 안에 첫 말풍선이 안 나오면 그냥 버리고 본 작업을 그대로 진행한다 (1.0.115 — 900ms → 3000ms) */
    const val TIMEOUT_MS = 3_000L
    /** 초고속 모델 응답 토큰 상한 — 1.0.115: 64 족쇄 삭제, 자연스러운 반응을 충분히 쓸 넉넉한 상한 */
    const val MAX_TOKENS = 512
    /** 말풍선에 붙는 모델 라벨 */
    const val MODEL_LABEL = "빠른 확인"
    /** 랜덤 고정 문구를 절대 쓰지 않는다 — 반드시 LLM 이 성격·말투 지침대로 생성한다 */
    const val USES_RANDOM_TEMPLATE = false
    /** 1.0.111 — 성격·말투 지침이 비어 있을 때만 쓰는 중립 착수 한 줄 (기다림 없이 즉시 표시 · 랜덤 아님) */
    const val FALLBACK_ACK = "응, 잠깐만. 바로 해 줄게."

    /** 1.0.118 — 온디바이스·로컬 초소형 모델(Gemma 4 E2B 등) 안전 기본 문구 */
    const val LOCAL_SAFE_FALLBACK = FALLBACK_ACK

    /** 1.0.118 — 온디바이스·로컬 초소형 모델로 판별되었는가 (litertlm · 로컬 LAN 서버 포함) */
    fun isLocalModel(providerId: String?, baseUrl: String?): Boolean =
        providerId == com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID ||
            com.nexus.agent.ai.ModelRoutePlanner.isLocalBaseUrl(baseUrl)

    /** 1.0.111 — 2단계 파이프라인 착수 한 줄 기본값 (LLM 응답 전/성격 지침 없음) */
    fun fallbackAck(): String = FALLBACK_ACK

    /** 1.0.99 — 없는 삭제 기능을 약속한 착수 문구를 대신하는 안전 안내 (삭제·제거 낱말을 쓰지 않는다) */
    const val DELETION_SAFE_NOTICE = "파일은 그대로 두고, 문서와 이미지처럼 종류별 폴더로 분류해서 옮길게."

    /** 파일 삭제·제거를 약속하는 표현 (NOX 에는 삭제 도구가 없다) */
    private val deletionRe = Regex("(?:삭제|제거|지워|지우|없애|없앨|버려|버릴|걸러내|폐기|정리해서 ?날려)")

    /** 1.0.99 — 삭제·제거를 약속하는 문구인가 */
    fun promisesDeletion(line: String): Boolean = deletionRe.containsMatchIn(line)

    /**
     * 1.0.99 — 삭제·제거를 약속한 착수 문구를 안전한 안내로 치환한다 (없는 기능을 예고하지 않는다).
     * 삭제 표현이 없으면 원문을 그대로 돌려준다.
     */
    fun filterDeletionPromise(line: String): String {
        if (!promisesDeletion(line)) return line
        return DELETION_SAFE_NOTICE
    }

    /** 1.0.99 — 삭제 약속을 막아야 하는 요청인가 (파일 정리·정리·파일·폴더·다운로드·사진·문서·저장소 문맥) */
    fun shouldGuardDeletion(goal: String): Boolean {
        val g = goal.trim()
        if (g.isEmpty()) return true
        if (com.nexus.agent.ai.FileOrganizeIntent.isRequest(g)) return true
        return listOf("정리", "파일", "폴더", "다운로드", "저장소", "사진", "문서").any { g.contains(it) }
    }

    // ─────────── 1.0.124 — 요청 복창("~해 달라는 거구나") 영구 차단 ───────────

    /** 1.0.124 — 복창이 걸렸을 때 대신 보여 주는 깔끔한 짧은 행동 예고 */
    const val ACTION_NOTICE = "바로 시작할게."

    /**
     * 1.0.124 — 사용자 요청을 되짚어 복창하는 패턴.
     *  예: "연타 테스트를 대신 해 달라는 거구나. 지금 바로 연타 동작을 시작할게." · "~하라는 거구나" · "~원하는 거구나" · "~테스트를 대신" · "~말한 거였구나"
     */
    private val requestEchoRe = Regex(
        "(?:해\\s*달라는\\s*거구나|해\\s*달라는\\s*거군|해\\s*달라는\\s*거야|해\\s*달라는\\s*건|" +
            "하라는\\s*거구나|하라는\\s*거군|하라는\\s*거야|하라는\\s*건|" +
            "라는\\s*거구나|라는\\s*거군|라는\\s*거야|라는\\s*건|" +
            "원하는\\s*거구나|원하는\\s*거군|원하는\\s*거야|원하는\\s*건|" +
            "바라는\\s*거구나|바라는\\s*거군|" +
            "테스트를\\s*대신|대신\\s*해\\s*달라는|" +
            "말한\\s*거였구나|말한\\s*거구나|말한\\s*거군|말한\\s*건|" +
            "요청한\\s*거구나|요청한\\s*거군|요청하신\\s*거구나|요청하신\\s*거군|" +
            "얘기한\\s*거구나|얘기한\\s*거군|이야기한\\s*거구나|" +
            "뜻인\\s*거구나|뜻이었구나|의미인\\s*거구나|의미였구나|" +
            "요청을\\s*복창|복창하고\\s*동은)"
    )

    /** 요청을 되짚어 복창하는 문구인가 */
    fun echoesRequest(line: String): Boolean = line.isNotBlank() && requestEchoRe.containsMatchIn(line)

    /** 복창 문구면 깔끔한 짧은 행동 예고([ACTION_NOTICE])로 바꾸고, 아니면 원문 그대로 */
    fun filterRequestEcho(line: String): String = if (echoesRequest(line)) ACTION_NOTICE else line

    /** 성격·말투 지침이 비어 있으면 null (고정 문구로 대신하지 않고 말풍선을 띄우지 않는다) */
    fun buildSystemPrompt(agentName: String, personality: String): String? {
        val p = personality.trim()
        if (p.isBlank()) return null
        val name = agentName.trim().take(24).ifBlank { "NOX" }
        // 1.0.118 — 부정 지시·금지 단어를 전면 제거한 짧고 긍정적인 지침 (작은 모델이 금지어를 거꾸로 따라 치지 않게)
        return "너는 사용자의 개인 AI 비서 $name 다. 사용자가 방금 요청을 보냈고, 지금 1단계로 바로 처리·답변을 시작한다. " +
            "사용자가 빈 화면으로 기다리지 않도록 곧 바로 해 준다는 첫 반응을 먼저 말하라. " +
            "규칙: ① 아래 [말투·성격] 지침 그대로 그 사람의 말투로 말하라(반말/존댓말·말버릇·문장 길이). " +
            "아래 예시 문장은 내용 참고용일 뿐이다 — 반말/존댓말은 반드시 [말투·성격]을 따르고, 한 답변 안에서 첫 문장부터 끝까지 하나의 말투로 통일하라. " +
            "② 사용자의 감정·성격에 자연스럽게 먼저 반응하고 바로 착수하라" +
            "(예: '알았어. 3D 씬 만들고 영상 녹화해 줄게.' · '응, 잠깐만. 바로 해 줄게.' · '응, 잠깐만. 설정 열어줄게.'). " +
            "③ 하고 싶은 말을 자연스럽게 끝까지 써라. " +
            "④ 사용자 요청에 바로 착수하는 말만 써라(예: '바로 확인해 볼게', '지금 열어 줄게'). " +
            "⑤ 이모지·머리말·설명 없이 말하듯 써라. " +
            "⑥ 이 앱에는 파일 삭제·제거 도구가 없다 — 파일 정리 요청에서는 분류·폴더 이동·이름 변경만 안내하라" +
            "(예: '문서와 이미지 종류별 폴더로 분류해서 옮겨 줄게'). " +
            "⑦ 'ㅇㅇ'·'안녕'·'고마워' 같은 가벼운 인사에는 착수 말을 생략한다. " +
            "⑧ 사용자의 요청을 '~해 달라는 거구나'·'~하라는 거구나'처럼 되풀이해 확인하지 말고, 곧바로 해 준다는 짧은 행동 예고만 한두 문장으로 써라(예: '바로 시작할게.').\n\n" +
            "# 말투·성격 (반드시 반영)\n" + p + "\n" + Prompt.TONE_LOCK_GUIDE
    }

    /** 사용자 요청(+ 직전 대화 맥락)을 넣어 착수 한 줄을 요청하는 사용자 프롬프트 — 길이 제한 없음 */
    fun buildUserPrompt(goal: String, recent: String = ""): String = buildString {
        if (recent.isNotBlank()) append("직전 대화:\n").append(recent.take(400)).append("\n\n")
        append("사용자가 방금 보낸 요청:\n").append(goal.trim().take(400))
        append("\n\n곧 바로 해 준다는 자연스러운 첫 반응 (위 말투·성격 그대로, 자연스럽게 끝까지, 2단계 본 답변이 이어짐):")
        append(Prompt.correctionNote(goal))
    }

    /** 너무 짧거나 인라인 명령 태그만 있는 요청, "ㅇㅇ"·"안녕" 같은 1초 인사는 건너뛴다 */
    fun shouldAck(goal: String): Boolean {
        val t = goal.trim()
        if (t.length < 2) return false
        if (t.startsWith(InlineCommandParser.OPEN)) return false
        // 1.0.111 — "안녕"·"ㅇㅇ"·"고마워" 같은 가벼운 인사에는 중복 착수 버블을 띄우지 않는다
        if (ChatQuickAckPolicy.isLightGreeting(t)) return false
        return true
    }

    /**
     * LLM 원문 → 화면에 띄울 착수 말. 통과 못 하면 null(무표시로 본 작업 직행).
     *  1.0.115 — **첫 줄만 남기거나 길이 때문에 버리지 않는다.** 여러 줄·빈 줄을 그대로 보존한다.
     *  - 첫 비어 있지 않은 줄의 머리말("NOX:", "첫 반응:" 등)·불릿만 제거
     *  - 코드 펜스·백틱·URL 은 착수 말로 적합하지 않아 거부
     *  - 삭제 약속 문구는 안전한 안내로 치환
     *  1.0.118 — [DegenerateTextGuard] 로 외계어·프롬프트 누출·반복 루프·미완결 토막을 차단.
     *  [localSafe] 가 true(온디바이스·로컬 초소형 모델)면 퇴화 응답을 [FALLBACK_ACK] 안전 문구로 대체한다.
     */
    fun sanitize(raw: String?, goal: String = "", localSafe: Boolean = false): String? {
        // 1.0.124 — 착수 말에 섞여 온 <bubble> 태그도 공통 스트리퍼로 100% 제거한다
        val cleaned = BubbleTags.strip(InlineCommandParser.stripTags(raw?.trim().orEmpty())).trim()
        if (cleaned.isEmpty()) return null
        if (cleaned.contains("```") || cleaned.contains("`")) return null
        if (cleaned.contains("http://") || cleaned.contains("https://")) return null
        if (DegenerateTextGuard.isDegenerate(cleaned)) return if (localSafe) LOCAL_SAFE_FALLBACK else null
        val lines = cleaned.split("\n").map { it.trimEnd() }.toMutableList()
        val firstIdx = lines.indexOfFirst { it.isNotBlank() }
        if (firstIdx < 0) return null
        var first = lines[firstIdx].trim()
        first = first.removePrefix("- ").removePrefix("• ").trim()
        val head = Regex("^(?:첫\\s*반응|첫\\s*톡|빠른\\s*확인|반응|NOX|녹스)\\s*[:：]\\s*", RegexOption.IGNORE_CASE)
        first = head.replaceFirst(first, "").trim()
        first = first.trim('"', '\'', '“', '”', '‘', '’', '「', '」', '*', ' ')
        lines[firstIdx] = first
        // 마지막 비어 있지 않은 줄의 감싼 따옴표도 정리
        val lastIdx = lines.indexOfLast { it.isNotBlank() }
        if (lastIdx != firstIdx) lines[lastIdx] = lines[lastIdx].trim().trim('"', '\'', '“', '”', '‘', '’', '「', '」', '*', ' ')
        // 빈 줄·여러 줄 그대로 보존 (길이 제한·자르기·드롭 없음)
        var text = lines.joinToString("\n").trim('\n', ' ', '\t')
        if (text.isBlank()) return null
        // 1.0.99 — 없는 삭제 기능을 약속하는 문구는 안전한 안내로 치환한다 (파일 정리·정리 요청에서)
        if (shouldGuardDeletion(goal)) text = filterDeletionPromise(text).trim()
        if (text.isBlank()) return null
        // 1.0.124 — "~해 달라는 거구나" 같은 요청 복창은 깔끔한 짧은 행동 예고로 대체한다
        text = filterRequestEcho(text).trim()
        if (text.isBlank()) return null
        // 1.0.118 — 머리말·따옴표를 정리한 뒤에도 퇴화 응답이면 차단
        if (DegenerateTextGuard.isDegenerate(text)) return if (localSafe) LOCAL_SAFE_FALLBACK else null
        return text
    }
}
