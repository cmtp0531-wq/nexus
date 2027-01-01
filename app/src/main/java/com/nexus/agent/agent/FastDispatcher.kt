package com.nexus.agent.agent

import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.FileExportIntent
import com.nexus.agent.ai.FileOrganizeIntent
import com.nexus.agent.ai.ForceDeviceCommand
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentRouter
import com.nexus.agent.data.Settings
import com.nexus.agent.github.GitHubPolicy
import org.json.JSONObject

/**
 * 1.0.115 — 통합 1단계 빠른 AI 디스패처 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 지시:
 *  - "ai가 생각할때 빠른 ai로 모든 도구를 설명하고 맞는 도구를 고르라고 하고 대화 ai가 그걸 적용하는거지"
 *  - "빠른 ai가 말 글자수 누가 제한해 놔서 계속 끊겨. 제한 넣지마. 질문을 다시 되짚는 느낌이잖아"
 *  - "대화 주제가 너무 많이 연결돼. 사용자가 화제를 바꾸면 그대로 가야하는데 …"
 *
 *  이전에는 FAST 호출이 라우터(한 단어) · 애매한 말 분류(한 글자) · 착수 말풍선(한 줄)으로 쪼개져
 *  최대 3번 따로 돌았다. 1.0.115 부터 **FAST 모델 1회 호출**로 아래를 한 번에 정한다.
 *   - route: NOX 전체 도구/모드 카탈로그 중 사용자 **의도**에 맞는 것 하나
 *   - topic_shifted: 이전 대화와 상관없는 새 화제/새 요청이면 true
 *   - quick_ack: 성격·말투대로 자연스럽게 먼저 반응 + 바로 착수
 *
 *  정규식 판별(writingIntent · IntentGate · 웹검색 규칙 등)은 오프라인/타임아웃 비상 폴백([fallback])으로만 내린다.
 */
enum class DispatchRoute(val wire: String, val label: String) {
    CHAT("CHAT", "일반 대화"),
    WRITING_BOX("WRITING_BOX", "글쓰기 박스"),
    CODING("CODING", "코딩"),
    DEVICE("DEVICE", "기기 조작"),
    WEB_SEARCH("WEB_SEARCH", "웹 검색"),
    DEEP_RESEARCH("DEEP_RESEARCH", "심층 리서치"),
    DEEP_THINK("DEEP_THINK", "깊게 생각하기"),
    FILE_EXPORT("FILE_EXPORT", "파일 생성"),
    SCHEDULE("SCHEDULE", "예약·일정"),
    REMOTE("REMOTE", "원격 기기 조작"),
    OPEN("OPEN", "앱·화면 열기");

    companion object {
        /** 모델이 대문자·소문자·공백을 섞어도 받아들인다. 모르는 값이면 null */
        fun fromWire(raw: String?): DispatchRoute? {
            val t = raw?.trim()?.uppercase()?.replace('-', '_')?.replace(' ', '_') ?: return null
            if (t.isEmpty()) return null
            return values().firstOrNull { it.wire == t } ?: when {
                t.contains("WRIT") || t == "글쓰기" || t == "WRITE" -> WRITING_BOX
                t.contains("COD") || t == "코딩" -> CODING
                t.contains("DEEP_RESEARCH") || t == "RESEARCH" || t == "리서치" || t == "조사" -> DEEP_RESEARCH
                t.contains("DEEP_THINK") || t == "THINK" || t == "깊게생각" -> DEEP_THINK
                t.contains("SEARCH") || t == "검색" || t == "웹검색" -> WEB_SEARCH
                t.contains("FILE") || t == "PDF" || t == "DOCX" || t == "파일" -> FILE_EXPORT
                t.contains("SCHEDULE") || t == "예약" || t == "일정" -> SCHEDULE
                t.contains("REMOTE") || t == "원격" -> REMOTE
                t.contains("OPEN") || t == "열기" -> OPEN
                t.contains("DEVICE") || t == "기기" || t == "기기조작" -> DEVICE
                t.contains("CHAT") || t == "TALK" || t == "대화" -> CHAT
                else -> null
            }
        }
    }
}

/** 통합 1단계 빠른 AI 결정 결과 */
data class DispatchDecision(
    val route: DispatchRoute,
    /** 이전 대화와 상관없는 새 화제/새 요청이면 true — 본 AI 에 넘기는 이전 문맥을 비우거나 최소화한다 */
    val topicShifted: Boolean = false,
    /** 성격·말투대로 자연스러운 첫 반응 + 착수. 길이 제한 없음 · 가벼운 인사면 빈 문자열 */
    val quickAck: String = "",
    /** "FAST_AI" = 통합 FAST JSON 응답을 해석한 것, "FALLBACK" = 오프라인·타임아웃 비상 정규식 폴백 */
    val source: String = SOURCE_FAST,
) {
    companion object {
        const val SOURCE_FAST = "FAST_AI"
        const val SOURCE_FALLBACK = "FALLBACK"
    }
}

object FastDispatcher {

    /** 통합 1단계 호출 최대 대기 — FAST 모델이 JSON + quick_ack 를 끝까지 쓸 시간 (말 끊김 방지) */
    const val TIMEOUT_MS = 4_000L
    /** 출력 토큰 상한 — 한 줄 제한 없이 자연스러운 반응 + JSON 을 충분히 쓸 수 있는 넉넉한 값 */
    const val MAX_TOKENS = 512
    /** 프롬프트에 함께 넘기는 직전 대화 턴 수 */
    const val CONTEXT_TURNS = 4
    /** JSON 응답이 이 길이를 넘으면 오염으로 보고 무시한다 */
    const val MAX_REPLY_CHARS = 4_000

    /** 화제가 바뀌었을 때 본 AI 에게 명시하는 지침 (사용자 원문 기반) */
    const val TOPIC_SHIFT_INSTRUCTION =
        "사용자가 화제를 바꿨으면 이전 주제를 억지로 끌어오거나 되짚지 마라. 새 화제에만 집중하라."

    /** 이전 대화와 상관없는 새 화제/새 요청인가를 판단할 때 모델에 주는 기준 */
    const val TOPIC_SHIFT_RULE =
        "- topic_shifted: 사용자의 현재 메시지가 이전 대화와 상관없는 **새 화제·새 요청**이면 true, 이전 대화의 맥락(같은 작업·후속 질문·계속·그거/아까 등)을 이어 가는 말이면 false. " +
            "확실하지 않으면 false. 새 화제로 판단했으면 본 AI 는 이전 대화를 전혀 끌어오지 않는다."

    /**
     * NOX 전체 도구/모드 카탈로그 — 키워드가 아니라 **의도**로 고르게 설명한다.
     * 각 항목은 와이어 이름 + 사람이 읽는 설명 + 대표 예시.
     */
    val TOOL_CATALOG: String =
        "1) CHAT — 일반 대화: 잡담, 인사, 질문·설명, 번역, 요약, 조언, 추천, 상식·학습 질문, 감정 반응, 글/코드/검색/조작이 필요 없는 모든 대화.\n" +
            "   예: \"안녕\", \"오늘 기분 어때?\", \"이 함수 설명해 줘\", \"영어로 번역해 줘\".\n" +
            "2) WRITING_BOX — 글쓰기 박스: 사용자가 **글이나 글(작성물) 자체를 써 달라고** 하면 언제나 WRITING_BOX 다. 결과는 말풍선 여러 개가 아니라 하나의 글쓰기 박스(카드)로 보여 준다. " +
            "분량(예: 1000자, 3장)만 말하고 주제가 없어도, 아무 말이나 채워 달라는 요청이어도 WRITING_BOX 다. " +
            "예: \"1000자 아무 말\", \"1000자로 써 줘\", \"독후감 써줘\", \"자기소개서 작성해 줘\", \"보고서 초안 써줘\", \"메일 써줘\", \"대본 써줘\", \"에세이 써 줘\", \"편지 써줘\", \"글 다듬어 줘\".\n" +
            "   주의: 코드·웹페이지·게임을 만들어 달라는 요청(CODING)이나 PDF·워드 파일 생성(FILE_EXPORT)은 WRITING_BOX 가 아니다. 게시판·앱에서 글을 쓰는 화면 조작(DEVICE)도 아니다.\n" +
            "3) CODING — 코딩: 앱·웹사이트·게임·스크립트·프로그램 코드를 새로 만들거나 고쳐 달라는 요청. " +
            "예: \"계산기 앱 만들어 줘\", \"HTML로 3D 게임 만들어\", \"이 코드 버그 고쳐 줘\". 명사(웹페이지, 앱, 게임)만 언급한 질문은 CODING 이 아니다.\n" +
            "4) DEVICE — 기기 조작: 이 태블릿을 직접 조작·실행. 앱/화면 열기·누르기·스크롤·입력, 설정 변경(와이파이·밝기·볼륨·방해금지), 알람·타이머·전화·문자, 스크린샷, " +
            "기기 안 파일 정리·분류·이동·이름 변경·폴더 생성·삭제, 외부 파일 다운로드·GitHub 가져오기, 백그라운드 웹 작업. " +
            "예: \"유튜브에서 노래 틀어\", \"아까 그 구글독스 지워\", \"다운로드 폴더 정리해\", \"깃허브에서 apk 불러와\", \"67페이지로 이동해\".\n" +
            "   특정 앱 이름(유튜브·크롬·독스·카톡·설정 등)이나 지시어(아까 그·방금 그·저거) + 명령형 동사(켜·꺼·열어·지워·삭제해·글 써 넣어)는 DEVICE 다. " +
            "단 \"구글 독스 문서 삭제 방법 알려줘\" 같은 방법 질문은 CHAT 이다.\n" +
            "5) WEB_SEARCH — 웹 검색: 최신 정보·날씨·뉴스·환율·주가·시세·실시간 사실이 필요해 인터넷에서 찾아야 하는 질문. 예: \"오늘 서울 날씨\", \"최신 AI 뉴스\", \"아이폰 가격 얼마야\".\n" +
            "6) DEEP_RESEARCH — 심층 리서치: 여러 자료를 깊이 조사·비교 분석해 구조화된 보고서가 필요한 요청. 예: \"자료 조사해 줘\", \"A와 B 비교 분석 보고서\", \"자세히 조사해서 정리해\".\n" +
            "7) DEEP_THINK — 깊게 생각하기: 여러 AI 관점이 필요한 복잡한 판단·토론·설계·원인 분석 질문. 예: \"이 문제 어떻게 해결할지 깊게 생각해\", \"찬반 의견 정리해\".\n" +
            "8) FILE_EXPORT — 파일 생성: PDF·워드(docx)·텍스트·HTML 같은 **실제 파일을 만들어/변환해** 달라는 요청. 예: \"11장 PDF 만들어\", \"이거 워드 파일로 뽑아줘\". " +
            "PDF 만드는 방법 질문은 CHAT/WEB_SEARCH 이고, 기존 파일을 찾아 다운로드하는 요청은 DEVICE 다.\n" +
            "9) SCHEDULE — 예약·일정: 반복 예약·리마인더·일정 등록/변경/목록. 예: \"매일 밤 9시에 알려줘\", \"예약 목록 보여줘\", \"아까 예약 취소해\".\n" +
            "10) REMOTE — 원격 기기 조작: 같은 계정의 **다른 기기**(이름을 지목한 휴대폰/태블릿)를 원격으로 조작. 예: \"내 휴대폰 잠금해제해\".\n" +
            "11) OPEN — 앱·화면 열기: 특정 앱·화면·URL 을 이름으로 지목해 열어 달라는 같은 기기 요청. 예: \"유튜브 열어줘\".\n" +
            "   (한 번에 여러 동작이 섞이면 \"~해서 ~해 줘\"의 **최종 의도**를 우선한다. 예: \"크롬 열어서 노래 검색해서 틀어\" → DEVICE.)\n" +
            "   (오타·줄임말·초성·불완전한 문장도 뜻으로 이해한다. 키워드 하나로 기계적으로 고르지 말 것: \"1000자 아무 말\" 은 분량만 말한 글쓰기 요청이므로 WRITING_BOX.)"

    /** 통합 FAST 디스패처 시스템 프롬프트 — JSON 하나만 출력한다 */
    fun systemPrompt(agentName: String = "NOX", personality: String = ""): String {
        val name = agentName.trim().take(24).ifBlank { "NOX" }
        val p = personality.trim()
        return buildString {
            append("너는 사용자의 개인 AI 비서 $name 의 1단계 빠른 AI 라우터다. 사용자가 방금 보낸 요청 하나를 읽고 아래 세 가지를 한 번의 응답으로 정해 **JSON 객체 하나만** 출력한다.\n\n")
            append("# NOX 전체 도구·모드 카탈로그\n")
            append(TOOL_CATALOG).append("\n\n")
            append("# 출력 형식 (JSON 객체 하나만 · 설명·코드펜스·머리말 금지)\n")
            append("{\"route\":\"CHAT|WRITING_BOX|CODING|DEVICE|WEB_SEARCH|DEEP_RESEARCH|DEEP_THINK|FILE_EXPORT|SCHEDULE|REMOTE|OPEN\",\"topic_shifted\":false,\"quick_ack\":\"...\"}\n\n")
            append("# 규칙\n")
            append("- route: 카탈로그를 모두 읽고 **사용자의 의도**에 정확히 맞는 것 하나만 고른다. 키워드 낱말이 아니라 \"사용자가 지금 실제로 무엇을 원하는가\"를 본다. 예: 분량만 말한 글쓰기 요청 \"1000자 아무 말\" → WRITING_BOX (CHAT 아님).\n")
            append(TOPIC_SHIFT_RULE).append("\n")
            append("- ").append(TOPIC_SHIFT_INSTRUCTION).append("\n")
            append("- quick_ack: 사용자가 빈 화면으로 기다리지 않도록, 곧 바로 해 준다는 반응·착수를 **아래 [말투·성격] 그대로** 써라. ")
            append("① 사용자의 감정·성격에 자연스럽게 먼저 반응하고 바로 착수하라(예: '알았어. 3D 씬 만들고 영상 녹화해 줄게.' · '응, 잠깐만. 바로 해 줄게.'). ")
            append("② 사용자의 요청에 바로 착수하는 말만 써라(예: '바로 확인해 볼게', '지금 열어 줄게'). ")
            append("③ 하고 싶은 말을 자연스럽게 끝까지 써라. ")
            append("④ 이모지·머리말·설명 없이 말하듯 자연스럽게 써라. ")
            append("⑤ 'ㅇㅇ'·'안녕'·'고마워' 같은 가벼운 인사에는 quick_ack 을 빈 문자열 \"\" 로 생략해도 된다. ")
            append("⑥ 이 앱에는 파일 삭제·제거 도구가 없다 — 파일 정리 요청에서는 분류·폴더 이동·이름 변경만 안내하라. ")
            append("⑦ quick_ack 안에 JSON·따옴표·코드펜스·URL 은 쓰지 마라(JSON 문자열로 안전하게 이스케이프).\n")
            append("- 이전 대화는 참고용일 뿐이다. 새 화제라고 판단하면 이전 내용을 완전히 무시해라.\n")
            if (p.isNotEmpty()) append("\n# 말투·성격 (quick_ack 에 반드시 반영)\n").append(p).append("\n")
        }
    }

    /** 직전 대화(+ 현재 메시지)를 넣은 사용자 프롬프트 */
    fun userPrompt(goal: String, recentTurns: List<Pair<String, String>> = emptyList()): String {
        val g = goal.trim().take(4_000)
        val recent = recentTurns.takeLast(CONTEXT_TURNS).takeIf { it.isNotEmpty() }?.joinToString("\n") { (who, text) ->
            val speaker = if (who.trim() == "사용자" || who.trim().equals("user", true)) "User" else "Assistant"
            speaker + ": " + text.replace(Regex("\\s+"), " ").trim().take(240)
        }.orEmpty()
        return buildString {
            if (recent.isNotBlank()) append("Previous conversation (context only — ignore completely if the new message shifts topic):\n").append(recent).append("\n\n")
            append("Current user message:\n").append(g).append("\n\nReply with the JSON object only.")
        }
    }

    /**
     * FAST 모델 원문(JSON)을 [DispatchDecision] 으로 해석한다.
     *  - 코드펜스·앞뒤 잡문·따옴표를 걷어내고 첫 `{ ... }` 객체를 꺼낸다.
     *  - route 가 카탈로그 밖이거나 비었으면 null (호출부가 [fallback] 사용).
     *  - quick_ack 은 **자르거나 버리지 않는다** (길이 제한 없음 · 줄바꿈 그대로).
     */
    fun parse(reply: String?): DispatchDecision? {
        val raw = reply?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > MAX_REPLY_CHARS) return null
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val jsonText = raw.substring(start, end + 1)
        val obj = runCatching { JSONObject(jsonText) }.getOrNull()
        val route: DispatchRoute?
        val shifted: Boolean
        val ack: String
        if (obj != null) {
            route = DispatchRoute.fromWire(obj.optString("route", obj.optString("mode", "")))
            shifted = when (val s = obj.opt("topic_shifted")) {
                is Boolean -> s
                is String -> s.trim().equals("true", true) || s.trim() == "1" || s.trim().equals("yes", true)
                is Number -> s.toInt() != 0
                else -> false
            }
            ack = obj.optString("quick_ack", obj.optString("ack", "")).trim()
        } else {
            // 아주 드문 깨진 JSON: 정규식으로 필드만 건진다
            route = DispatchRoute.fromWire(Regex("\"route\"\\s*:\\s*\"([^\"]+)\"").find(jsonText)?.groupValues?.getOrNull(1))
            shifted = Regex("\"topic_shifted\"\\s*:\\s*(true|false)").find(jsonText)?.groupValues?.getOrNull(1)?.equals("true", true) == true
            ack = Regex("\"quick_ack\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"", RegexOption.DOT_MATCHES_ALL).find(jsonText)?.groupValues?.getOrNull(1)
                ?.replace("\\n", "\n")?.replace("\\\"", "\"")?.trim().orEmpty()
        }
        if (route == null) return null
        // 1.0.118 — quick_ack 이 외계어·프롬프트 누출·반복 루프면 빈 문자열로 버린다 (호출부가 안전 기본 문구로 대체)
        val safeAck = if (ack.isNotEmpty() && DegenerateTextGuard.isDegenerate(ack)) "" else ack
        return DispatchDecision(route = route, topicShifted = shifted, quickAck = safeAck, source = DispatchDecision.SOURCE_FAST)
    }

    /**
     * 정규식 폴백 — **오프라인/타임아웃 등 FAST 응답을 못 받았을 때만** 쓰는 비상 판별.
     *  평소에는 절대 먼저 개입하지 않는다 (통합 FAST 디스패처 결과가 우선).
     */
    fun fallback(
        goal: String,
        pendingDeviceWork: Boolean = false,
        recentFileWork: Boolean = false,
        writingMode: Boolean = false,
        searchMode: String = Settings.SEARCH_OFF,
        deepThink: Boolean = false,
    ): DispatchDecision {
        val t = goal.trim()
        val route: DispatchRoute = when {
            ForceDeviceCommand.isForced(t) -> DispatchRoute.DEVICE
            ScheduleTools.isScheduleRequest(t) -> DispatchRoute.SCHEDULE
            FileExportIntent.isFileExportRequest(t) -> DispatchRoute.FILE_EXPORT
            FileOrganizeIntent.isRequest(t) || FileOrganizeIntent.isFollowUpMove(t, recentFileWork) -> DispatchRoute.DEVICE
            IntentGate.isAppCommand(t) || IntentGate.decide(t, pendingDeviceWork) == IntentGate.Gate.DEVICE -> DispatchRoute.DEVICE
            GitHubPolicy.isGitHubWork(t) || BackgroundWebPolicy.shouldUseBackground(t) -> DispatchRoute.DEVICE
            CodingFlow.isCodingRequest(t) || CodingFlow.isHeavyWebCoding(t) -> DispatchRoute.CODING
            looksLikeWritingRequest(t, writingMode) -> DispatchRoute.WRITING_BOX
            searchMode == Settings.SEARCH_DEEP || IntentGate.wantsResearch(t) -> if (WebAnswer.needsSearch(t) || IntentGate.wantsResearch(t)) DispatchRoute.DEEP_RESEARCH else DispatchRoute.CHAT
            searchMode == Settings.SEARCH_QUICK || WebAnswer.needsSearch(t) -> DispatchRoute.WEB_SEARCH
            deepThink && DeepThink.isQuestion(t) -> DispatchRoute.DEEP_THINK
            Prompt.isOpenRequest(t) -> DispatchRoute.OPEN
            else -> DispatchRoute.CHAT
        }
        return DispatchDecision(route = route, topicShifted = false, quickAck = "", source = DispatchDecision.SOURCE_FALLBACK)
    }

    /** 오프라인 폴백용 글쓰기 판별 — "1000자 아무 말" 처럼 분량만 말해도 글쓰기 요청으로 본다 */
    fun looksLikeWritingRequest(goal: String, writingMode: Boolean = false): Boolean {
        val t = goal.trim()
        if (t.isEmpty()) return false
        if (CodingFlow.isCodingRequest(t) || CodingFlow.isHeavyWebCoding(t)) return false
        if (FileExportIntent.isFileExportRequest(t)) return false
        if (IntentGate.decide(t) == IntentGate.Gate.DEVICE) return false
        val lengthOnly = Regex("\\d+\\s*(?:자|글자|단어|문장|줄|장|쪽)\\s*(?:로|정도|분량|가량)?\\s*(?:아무\\s*말|아무말|써|채워|만들|작성|글)").containsMatchIn(t) ||
            Regex("^(?:\\d+\\s*(?:자|글자)\\s*)?아무\\s*말(?:이나)?(?:\\s*(?:써|채워|만들|적어).*)?$").containsMatchIn(t)
        if (lengthOnly) return true
        val cue = Regex("써\\s*(?:줘|라|주세요)|써줘|쓰\\s*(?:줘|라)|작성(?:해|해\\s*줘|해줘)|다듬(?:어|어\\s*줘)|첨삭|초안|독후감|에세이|자기소개서|보고서|기사문?|대본|시나리오|메일|편지|노래 ?가사|가사").containsMatchIn(t)
        val strongModal = writingMode && (t.contains("써") || t.contains("쓰") || t.contains("작성") || t.contains("글"))
        return cue || strongModal
    }

    /** 이전 대화 문맥 처리 — 화제가 바뀌었으면 과감히 비우고 새 화제 집중 지침만 남긴다 */
    fun contextFor(conversation: String, decision: DispatchDecision): String =
        if (decision.topicShifted) TOPIC_SHIFT_INSTRUCTION else conversation

    /** 본 AI 시스템 프롬프트에 붙는 화제 전환 지침 (topic_shifted == true 일 때만) */
    fun topicShiftSystemNote(topicShifted: Boolean): String =
        if (topicShifted) "\n\n# 화제 전환\n- $TOPIC_SHIFT_INSTRUCTION" else ""

    /** 통합 FAST 결과를 기존 [AiRoute] 파이프라인으로 옮긴다 (새 경로는 새 enum 값으로) */
    fun toAiRoute(route: DispatchRoute): AiRoute = when (route) {
        DispatchRoute.CHAT -> AiRoute.CHAT
        DispatchRoute.WRITING_BOX -> AiRoute.WRITING_BOX
        DispatchRoute.CODING -> AiRoute.CODING
        DispatchRoute.DEVICE -> AiRoute.DEVICE
        DispatchRoute.WEB_SEARCH -> AiRoute.SEARCH
        DispatchRoute.DEEP_RESEARCH -> AiRoute.DEEP_RESEARCH
        DispatchRoute.DEEP_THINK -> AiRoute.DEEP_THINK
        DispatchRoute.FILE_EXPORT -> AiRoute.FILE
        DispatchRoute.SCHEDULE -> AiRoute.SCHEDULE
        DispatchRoute.REMOTE -> AiRoute.REMOTE
        DispatchRoute.OPEN -> AiRoute.OPEN
    }

    /**
     * 안전 가드레일 — 과거에 실제로 오판 사고가 났던 요청(파일 정리·후속 재분류·앱 명령 삭제·백그라운드/깃허브·외부 파일 다운로드)은
     * FAST AI 가 다른 경로를 골라도 DEVICE(도구 루프)로 바로잡는다. (라우터 규칙을 그대로 보존)
     */
    fun guardrails(
        decision: DispatchDecision,
        goal: String,
        pendingDeviceWork: Boolean = false,
        recentFileWork: Boolean = false,
    ): DispatchDecision {
        val t = goal.trim()
        val bgTools = GitHubPolicy.isGitHubWork(t) || BackgroundWebPolicy.isBackgroundRequest(t)
        val r: DispatchRoute = when {
            ForceDeviceCommand.isForced(t) -> DispatchRoute.DEVICE
            FileOrganizeIntent.isRequest(t) -> DispatchRoute.DEVICE
            FileOrganizeIntent.isFollowUpMove(t, recentFileWork) -> DispatchRoute.DEVICE
            IntentGate.isAppCommand(t) -> DispatchRoute.DEVICE
            pendingDeviceWork && DeviceHandoff.isContinuation(t) -> DispatchRoute.DEVICE
            bgTools && (decision.route == DispatchRoute.CHAT || decision.route == DispatchRoute.FILE_EXPORT || decision.route == DispatchRoute.WRITING_BOX) -> DispatchRoute.DEVICE
            decision.route == DispatchRoute.FILE_EXPORT -> {
                val plan = FileExportIntent.detect(t)
                when {
                    plan != null -> DispatchRoute.FILE_EXPORT
                    IntentRouter.isExternalFileFetch(t) -> DispatchRoute.DEVICE
                    else -> DispatchRoute.CHAT
                }
            }
            decision.route == DispatchRoute.WRITING_BOX && (CodingFlow.isCodingRequest(t) || CodingFlow.isHeavyWebCoding(t)) -> DispatchRoute.CODING
            decision.route == DispatchRoute.CHAT && IntentGate.decide(t, pendingDeviceWork) == IntentGate.Gate.DEVICE -> DispatchRoute.DEVICE
            else -> decision.route
        }
        return if (r == decision.route) decision else decision.copy(route = r)
    }

    /** 생각 과정 카드에 남기는 한 줄 */
    fun thoughtFor(route: DispatchRoute, topicShifted: Boolean = false): String {
        val what = when (route) {
            DispatchRoute.CHAT -> "실행할 조작 없이 대화로 답하면 되는 말"
            DispatchRoute.WRITING_BOX -> "하나의 글쓰기 박스로 보여 줄 글을 써 달라는 말"
            DispatchRoute.CODING -> "코드를 만들어 주거나 고쳐 달라는 말"
            DispatchRoute.DEVICE -> "이 태블릿을 직접 조작해 달라는 말"
            DispatchRoute.WEB_SEARCH -> "최신 정보를 웹에서 찾아야 하는 말"
            DispatchRoute.DEEP_RESEARCH -> "여러 자료를 깊이 조사해야 하는 말"
            DispatchRoute.DEEP_THINK -> "여러 관점으로 깊게 생각해야 하는 질문"
            DispatchRoute.FILE_EXPORT -> "PDF·문서 같은 실제 파일을 만들어 달라는 말"
            DispatchRoute.SCHEDULE -> "예약·일정을 등록해 달라는 말"
            DispatchRoute.REMOTE -> "같은 계정의 다른 기기를 원격으로 조작해 달라는 말"
            DispatchRoute.OPEN -> "특정 앱이나 화면을 열어 달라는 말"
        }
        val shift = if (topicShifted) " · 새 화제로 전환" else ""
        return "요청 파악 · $what → ${route.label}$shift"
    }
}
