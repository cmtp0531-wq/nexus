package com.nexus.agent.ai

/**
 * 1.0.80 — FAST AI 의도 라우터 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 지시: "아니 저거를 ai가 생각해야지 걍 확률로 하면 어떻게해"
 *  → 키워드/정규식 찍기가 AI 보다 먼저 낚아채지 않도록, 문맥·항의·복합 의도가 섞인 문장은
 *    FAST 모델이 직전 대화 2~4턴과 함께 {CHAT | DEVICE | REMOTE | CODING | SEARCH | OPEN | SCHEDULE} 중
 *    무엇인지 **직접 판단**하게 한다.
 *
 *  - 0초에 바로 처리 가능한 아주 짧은 정형 명령("안녕", "뒤로 가", "설정 열어")만 AI 라우터를 건너뛴다.
 *  - 8자 이상이거나 "왜", "아니", "그거", "다시", "말고" 같은 문맥 표현이 있으면 AI 라우터를 탄다.
 *  - AI 라우터가 CHAT 이라고 하면 코딩·검색 파이프라인으로 절대 새지 않고 대화로 답한다.
 */
enum class AiRoute(val label: String) {
    CHAT("일반 대화"),
    DEVICE("기기 조작"),
    REMOTE("원격 기기 조작"),
    CODING("코드 작성·수정"),
    SEARCH("웹 검색"),
    OPEN("앱·화면 열기"),
    SCHEDULE("예약·일정"),
    /** 1.0.81 — 실제 파일(.pdf/.docx/.txt/.html) 생성·변환 ("11장 pdf 만들어" 등) — 절대 웹 검색으로 보내지 않는다 */
    FILE("파일 생성"),
    /** 1.0.115 — 통합 FAST 디스패처의 단일 글쓰기 박스 경로 ("1000자 아무 말" → 말풍선 분할 없이 카드 하나) */
    WRITING_BOX("글쓰기 박스"),
    /** 1.0.115 — 통합 FAST 디스패처의 심층 리서치 경로 (여러 자료 조사 → 구조화 보고서) */
    DEEP_RESEARCH("심층 리서치"),
    /** 1.0.115 — 통합 FAST 디스패처의 깊게 생각하기 경로 (여러 AI 관점 종합) */
    DEEP_THINK("깊게 생각하기"),
}

object IntentRouter {

    /** AI 라우터에 함께 넘기는 직전 대화 턴 수 (2~4턴) */
    const val CONTEXT_TURNS = 4
    const val ROUTER_TIMEOUT_MS = 1_500L
    const val ROUTER_MAX_TOKENS = 12

    /** 문맥·항의·복합 의도를 나타내는 말 */
    val contextMarkers: List<String> = listOf(
        "왜", "아니", "그거", "그건", "그것", "다시", "말고", "했잖아", "하라고", "하지 마", "하지마",
        "잠깐", "아까", "방금", "저거", "이거", "그만", "취소", "뭐라", "라고",
    )

    /** AI 라우터를 거치지 않고 0초에 바로 처리해도 되는 아주 짧은 정형 명령 */
    val trivialCommands: List<String> = listOf(
        "안녕", "안녕하세요", "하이", "고마워", "고마워요", "감사", "응", "어", "네", "ㅇㅇ", "ㅋㅋ",
        "뒤로 가", "뒤로가", "뒤로", "홈으로", "홈", "홈 화면",
        "위로 스크롤", "아래로 스크롤", "스크린샷", "화면 캡처", "볼륨 올려", "볼륨 내려", "음소거",
        "설정 열어", "설정 열어줘", "유튜브 열어", "유튜브 열어줘", "크롬 열어", "크롬 열어줘",
        "카메라 열어", "계산기 열어", "시계 열어", "지도 열어", "전화 열어", "문자 열어", "갤러리 열어",
        "와이파이 켜", "와이파이 꺼", "블루투스 켜", "손전등 켜", "손전등 꺼", "화면 꺼", "화면 잠가",
        "타이머 맞춰", "알람 맞춰", "다시", "멈춰",
    )

    /**
     * 아주 짧고 뜻이 분명한 0초 정형 명령인가.
     *  - 8자 이하 + 문맥 표현 없음 + 질문 아님 + [trivialCommands] 또는 극단적으로 짧은 조작어.
     */
    fun isTrivialFastCommand(text: String): Boolean {
        val t = text.trim().trimEnd('.', '!', '~').trim()
        if (t.isEmpty()) return false
        if (t.length > 8) return false
        if (contextMarkers.any { t.contains(it) }) return false
        if (t.endsWith("?")) return false
        val norm = t.replace(Regex("\\s+"), " ")
        if (trivialCommands.any { it == norm || it == norm.replace(Regex("줘$"), "") }) return true
        // "타이머 5분" · "알람 7시" 같은 짧은 시간 명령
        if (norm.length <= 8 && (norm.startsWith("타이머") || norm.startsWith("알람")) &&
            Regex("\\d").containsMatchIn(norm) && !contextMarkers.any { norm.contains(it) }
        ) return true
        // "뒤로 가줘" · "위로 올려" 같은 4자 내외 단발 동작
        return norm.length <= 5 && Regex("^(?:뒤로|홈으로|위로|아래로|내려|올려|켜|꺼|열어|틀어|재생|멈춰|잠가)").containsMatchIn(norm)
    }

    /**
     * AI 라우터에게 물어봐야 하는 문장인가.
     *  - 0초 정형 명령이면 false
     *  - 8자 이상이거나, 문맥 표현("왜"·"아니"·"그거"·"다시"·"말고"…)이 있거나, 질문형이면 true
     */
    fun needsAiRouting(text: String, pendingDeviceWork: Boolean = false, recentFileWork: Boolean = false): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        // 1.0.100 — 직전 미완료 기기·파일 작업 뒤의 짧은 계속·확인 발화("계속" · "어" · "진행해" …)는 AI 라우터를 거칠 필요 없이 바로 기기 조작으로 이어 간다
        if (pendingDeviceWork && com.nexus.agent.agent.DeviceHandoff.isContinuation(t)) return false
        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령("코딩이면 무조건 넣어" 등)은 AI 라우터 없이 바로 파일 도구로 간다
        if (FileOrganizeIntent.isFollowUpMove(t, recentFileWork)) return false
        // 1.0.99 — 강제 조작 호출어는 AI 라우터를 거치지 않고 도구 실행으로 직결한다
        if (ForceDeviceCommand.isForced(t)) return false
        if (isTrivialFastCommand(t)) return false
        if (t.length >= 8) return true
        if (contextMarkers.any { t.contains(it) }) return true
        if (t.endsWith("?") || t.contains("어때") || t.contains("뭐야") || t.contains("어떻게")) return true
        return false
    }

    /** FAST 라우터용 시스템 프롬프트 — 정확히 한 단어만 답한다 */
    fun systemPrompt(): String =
        "You are the intent router of NOX, an Android tablet AI assistant.\n" +
            "Read the user's current message together with the previous conversation turns (context only).\n" +
            "Decide what the user actually wants DONE right now and reply with exactly ONE word:\n" +
            "CHAT, DEVICE, REMOTE, CODING, SEARCH, OPEN, SCHEDULE, or FILE.\n" +
            "\n" +
            "Definitions:\n" +
            "- CHAT: talk, answer a question, explain, translate, simple advice or small talk. Never code or web-search.\n" +
            "- DEVICE: operate THIS tablet now (lock/unlock the screen, open apps, tap, scroll, volume, brightness, settings, alarm, timer, screenshot).\n" +
            "- REMOTE: control ANOTHER device signed into the same account (named phone/tablet, remote lock/unlock).\n" +
            "- OPEN: open a specific app, URL, or screen by name.\n" +
            "- SEARCH: needs fresh information from the web (news, weather, prices, latest facts).\n" +
            "- CODING: the user clearly asks to BUILD or FIX code (an app, game, website, script) right now.\n" +
            "- SCHEDULE: recurring schedule, reminder, or appointment.\n" +
            "- FILE: the user asks to CREATE or CONVERT an actual file (.pdf, .docx, .txt, .html) right now — e.g. \"11장 pdf 만들어\", \"이거 pdf로 만들어\", \"워드 파일로 뽑아줘\", \"make a 11-page PDF\". This is NEVER SEARCH even when the word PDF appears; questions about HOW to make a PDF (\"pdf 만드는 법\") are CHAT or SEARCH, not FILE.\n" +
            "- FILE is ONLY for creating or converting a new document (PDF/Word). A request to FIND, FETCH, DOWNLOAD or bring an EXISTING file (e.g. \"apk파일 불러와줘\", \"깃허브에서 다운로드\", \"가장 최근에 수정된 프로젝트 apk\") is NEVER FILE — choose DEVICE (background web / GitHub tools).\n" +
            "- FILE is NEVER for organizing, sorting, grouping, moving, renaming or scanning files/folders already on this device. A request like \"핸드폰의 파일들 카테고리별로 묶고 이름도 바꿔서 정리해줘\", \"다운로드 폴더 정리해줘\", \"파일 이름 바꿔줘\", \"폴더 만들어줘\" is DEVICE (file tools: list_files, mkdir, move_file, rename_file) — NEVER CHAT and NEVER FILE.\n" +
            "\n" +
            "Important rules:\n" +
            "- A request to make or convert a PDF/Word file must be routed to FILE, never to SEARCH.\n" +
            "- \"불러와줘\", \"다운로드\", \"apk\", \"깃허브\", \"앱뒤에서\", \"백그라운드\", \"크롬\" 같은 외부 파일 조회·다운로드·웹/GitHub 요청은 파일을 새로 만드는 것이 아니므로 절대 FILE 이 아니다 — DEVICE 로 보내 뒷단 도구가 실제로 가져오게 한다.\n" +
            "- A request about the CURRENT screen or open document — e.g. \"67페이지로 이동\", \"30쪽으로 가\", \"지금 파일 열려있는데\", \"이 화면 봐봐\" — is DEVICE (read/operate this tablet's current screen), NEVER SEARCH.\n" +
            "- Complaints, corrections, questions and refusals such as \"왜 ~ 여는데\", \"~하라고 했잖아\", \"하지 마\", \"아니 ~\" describe a WRONG action the assistant just took. Route to what the user actually wanted (often REMOTE or DEVICE), never to the wrong pipeline.\n" +
            "- A noun like \"웹페이지\", \"앱\", \"사이트\", \"게임\" alone is NEVER CODING. Only choose CODING when the user clearly asks to create or fix code.\n" +
            "- Organizing/moving/renaming/scanning the tablet's files is a real action (DEVICE), NOT chat: never reply CHAT to a request to organize, sort, group, move, rename or scan files/folders on this device.\n" +
            // 1.0.101 — 파일 정리 직후의 후속 재분류·이동은 "코딩"이 들어가도 CODING·CHAT 이 아니라 파일 이동(DEVICE)
            "- RIGHT AFTER organizing or moving files on this device (previous turns mention folders/files moved, classified or kept), a follow-up re-sorting command such as \"코딩이면 무조건 넣어\", \"개발한 거잖아 넣어\", \"개발 파일은 다 넣어\", \"게임이면 넣어\", \"~이면 넣어\", \"~는 다 ~에 넣어\", \"~폴더로 옮겨\", \"~로 묶어\", \"~빼\", \"~따로 둬\", \"~유지해\" is DEVICE (move files with file tools) — NEVER CODING and NEVER CHAT, even when the words 코딩 / 개발 / 앱 / 코드 / 게임 appear. Do not write code or an example app for it.\n" +
            "- A message that starts with a force-device call prefix such as \"/조작\", \"!조작\", \"/제어\", \"/실행\", \"/기기\", \"조작:\", \"명령:\", \"녹스 조작\" (e.g. \"/조작 파일정리해줘\") is ALWAYS DEVICE — the user is forcing the device tool loop, never CHAT.\n" +
            "- Choose CHAT when the message is just a question, complaint, or conversation with no action to perform.\n" +
            // 1.0.100 — 직전 미완료 기기·파일 작업 뒤의 짧은 계속/확인 발화는 이어서 DEVICE
            "- A short continuation or confirmation such as \"계속\", \"어\", \"응\", \"ㅇㅇ\", \"그래\", \"진행해\", \"해줘\" right after an unfinished device/file task or an assistant promise to do it (e.g. \"파일 정리할게\", \"분류할게\") is DEVICE — continue that device task, never CHAT.\n" +
            // 1.0.102 — 지시어 + 앱 이름 + 명령형 동사는 DEVICE (절대 SEARCH 아님)
            "- A command with a deictic reference (\"아까 그\", \"방금 그\", \"저거\", \"그거\", \"이거\") or an app name (구글독스/독스/드라이브/카톡/유튜브/크롬/인스타/메모/노션/갤러리/사진/문자/전화/설정) plus an imperative verb (지워, 삭제해, 없애, 제거해, 닫아, 꺼줘, 켜줘, 열어, 수정해, 고쳐, 비워, 되돌려, 취소해, 멈춰, 중단해, 나가, 저장해, 보내) is DEVICE — e.g. \"아까 그 구글독스 지워\" → DEVICE (NOT WEB_SEARCH, NOT CHAT): the user wants the assistant to actually delete/open/close it on THIS tablet. Only questions about HOW (\"구글 독스 문서 삭제 방법 알려줘\", \"왜 안 돼?\", \"뭐야?\") are CHAT or SEARCH.\n" +
            "Reply with ONE word only."

    /** 직전 2~4턴을 맥락으로 붙인 라우터 입력 */
    fun userPrompt(goal: String, recentTurns: List<Pair<String, String>> = emptyList()): String {
        val g = goal.trim().take(800)
        if (recentTurns.isEmpty()) return "Current user message: $g"
        val ctx = recentTurns.takeLast(CONTEXT_TURNS).joinToString("\n") { (who, text) ->
            val speaker = who.trim().let { if (it == "사용자" || it.equals("user", true)) "User" else "Assistant" }
            speaker + ": " + text.replace(Regex("\\s+"), " ").trim().take(260)
        }
        return "Previous conversation (context only):\n$ctx\n\nCurrent user message: $g"
    }

    /** 라우터 응답(한 단어)을 [AiRoute] 로 해석한다. 알 수 없으면 null */
    fun parseRoute(reply: String): AiRoute? {
        val t = reply.trim().uppercase()
        if (t.isEmpty() || t.length > 40) return null
        val words = t.split(Regex("[^A-Z가-힣]+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return null
        // 구체적인 경로부터 확인 (CHAT 은 마지막)
        if ("REMOTE" in words || "원격" in words || "원격조작" in words) return AiRoute.REMOTE
        if ("FILE" in words || "PDF" in words || "DOCX" in words || "파일" in words || "파일생성" in words) return AiRoute.FILE
        if ("SCHEDULE" in words || "예약" in words || "일정" in words) return AiRoute.SCHEDULE
        if ("WRITING_BOX" in words || ("WRITING" in words && "BOX" in words)) return AiRoute.WRITING_BOX
        if ("DEEP_RESEARCH" in words) return AiRoute.DEEP_RESEARCH
        if ("DEEP_THINK" in words) return AiRoute.DEEP_THINK
        if ("CODING" in words || "CODE" in words || "코딩" in words || "코드" in words) return AiRoute.CODING
        // 1.0.81 — 현재 화면·문서 맥락(화면/SCREEN/현재/문서)은 검색보다 기기 조작 우선
        if ("SCREEN" in words || "화면" in words || "현재" in words || "문서" in words) return AiRoute.DEVICE
        if ("SEARCH" in words || "검색" in words || "웹검색" in words) return AiRoute.SEARCH
        if ("OPEN" in words || "열기" in words) return AiRoute.OPEN
        if ("DEVICE" in words || "디바이스" in words || "기기" in words || "기기조작" in words) return AiRoute.DEVICE
        if ("CHAT" in words || "TALK" in words || "대화" in words || "일반대화" in words) return AiRoute.CHAT
        return null
    }

    /** 1.0.96 — 파일 생성(FILE)이 아니라 외부 파일을 찾아 불러오거나 다운로드/웹·GitHub에서 가져오려는 요청 낱말 */
    val FILE_FETCH_WORDS: List<String> = listOf(
        "불러와", "불러오", "불러줘", "가져와", "가져오", "다운로드", "다운받",
        "apk", "깃허브", "깃헙", "github", "앱뒤", "앱 뒤", "뒤에서", "백그라운드", "크롬", "chrome",
        "웹에서", "사이트에서", "인터넷에서", "링크", "url",
    )

    /**
     * 1.0.96 — 실제 PDF·문서 생성(FileExportIntent.detect != null)이 아니라면 FILE 경로를 금지해야 하는 요청인가.
     *  "내가 안보이게 앱뒤에서 크롬에서 깃허브 열어서 가장 최근에 수정된 프로젝트 apk파일 불러와줘" 처럼
     *  외부 파일을 조회·다운로드하는 말은 파일 생성이 아니다.
     */
    fun isExternalFileFetch(goal: String): Boolean {
        val t = goal.lowercase()
        if (FileExportIntent.detect(goal) != null) return false
        return FILE_FETCH_WORDS.any { t.contains(it) }
    }

    /** 1.0.98 — 기기 안 파일 정리·분류·묶기·이동·이름 변경·폴더 생성·스캔 요청인가 (절대 CHAT 으로 보내지 않는다) */
    fun isFileOrganizeRequest(goal: String): Boolean = FileOrganizeIntent.isRequest(goal)

    /**
     * 1.0.96 — AI 라우터·폴백이 고른 경로를 규칙으로 한 번 더 다듬는다.
     *  - FILE 은 실제 파일 생성 계획(FileExportIntent.detect != null)이 있을 때만 허용한다.
     *  - 계획이 없는데 FILE 이면: 외부 파일 조회·다운로드·웹/GitHub 요청은 도구 루프(DEVICE)로, 나머지는 대화(CHAT)로 보낸다.
     * 1.0.98 — 기기 안 파일 정리·이동·이름 변경·폴더 생성·스캔 요청은 라우터가 CHAT·FILE 로 골라도 항상 DEVICE(파일 도구 루프)로 보낸다.
     */
    fun refineRoute(route: AiRoute, goal: String, pendingDeviceWork: Boolean = false, recentFileWork: Boolean = false): AiRoute {
        // 1.0.100 — 직전 미완료 기기·파일 작업 뒤의 짧은 계속·확인 발화("계속" · "어" · "응" · "진행해")는 라우터가 CHAT 을 골라도 이어서 DEVICE 로 실행한다
        if (pendingDeviceWork && com.nexus.agent.agent.DeviceHandoff.isContinuation(goal)) return AiRoute.DEVICE
        // 1.0.99 — 강제 조작 호출어가 붙은 요청은 라우터가 CHAT·FILE·SEARCH 를 골라도 항상 DEVICE(도구 실행)로 바로잡는다
        if (ForceDeviceCommand.isForced(goal)) return AiRoute.DEVICE
        if (FileOrganizeIntent.isRequest(goal)) return AiRoute.DEVICE
        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령("코딩이면 무조건 넣어" · "개발한 거잖아 넣어")은
        //           라우터가 CHAT·CODING·FILE 을 골라도 "코딩" 낱말 때문에 코드 생성으로 새지 않고 파일 도구(DEVICE)로 바로잡는다
        if (FileOrganizeIntent.isFollowUpMove(goal, recentFileWork)) return AiRoute.DEVICE
        // 1.0.102 — "아까 그 구글독스 지워" 같은 앱 이름·지시어 + 명령형 동사 요청은
        //           라우터가 SEARCH·CHAT·OPEN 을 골라도 웹 검색·대화가 아니라 기기 조작(DEVICE)으로 바로잡는다
        if (IntentGate.isAppCommand(goal)) return AiRoute.DEVICE
        // 1.0.99 — 짧은 구어체 기기·앱·화면 조작 명령("와이파이 꺼" · "밝기 올려" · "앱 닫아" · "눌러줘" …)은 라우터가 CHAT 을 골라도 DEVICE 로 바로잡는다
        if (route == AiRoute.CHAT && IntentGate.decide(goal) == IntentGate.Gate.DEVICE) return AiRoute.DEVICE
        if (route != AiRoute.FILE) return route
        if (FileExportIntent.detect(goal) != null) return AiRoute.FILE
        return if (isExternalFileFetch(goal)) AiRoute.DEVICE else AiRoute.CHAT
    }

    /**
     * AI 라우터 응답이 없거나 해석할 수 없을 때의 안전한 폴백.
     *  - 문맥·항의 문장에는 키워드 규칙을 되도록 쓰지 않고, 잠금해제·원격 기기 조작만 원격/기기로 보낸다.
     *  - 그 밖에는 일반 대화(CHAT)로 둔다 (코딩·검색으로 함부로 새지 않게).
     */
    fun fallbackRoute(goal: String, pendingDeviceWork: Boolean = false, recentFileWork: Boolean = false): AiRoute {
        val t = goal.lowercase().trim()
        // 1.0.100 — 직전 미완료 기기·파일 작업 뒤의 짧은 계속·확인 발화는 라우터 응답이 없어도 대화로 새지 않고 DEVICE 로 이어 간다
        if (pendingDeviceWork && com.nexus.agent.agent.DeviceHandoff.isContinuation(goal)) return AiRoute.DEVICE
        // 1.0.99 — 강제 조작 호출어가 붙은 요청은 라우터 응답이 없어도 대화로 새지 않고 도구 실행으로 직결한다
        if (ForceDeviceCommand.isForced(goal)) return AiRoute.DEVICE
        // 1.0.98 — 기기 안 파일 정리·분류·이동·이름 변경·폴더 생성·스캔 요청은 라우터 응답이 없어도 대화(CHAT)로 새지 않게 파일 도구 루프로 보낸다
        if (FileOrganizeIntent.isRequest(goal)) return AiRoute.DEVICE
        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령은 라우터 응답이 없어도 CODING·CHAT 이 아니라 파일 도구(DEVICE)
        if (FileOrganizeIntent.isFollowUpMove(goal, recentFileWork)) return AiRoute.DEVICE
        // 1.0.102 — "아까 그 구글독스 지워" 같은 앱 이름·지시어 + 명령형 동사 요청은 라우터 응답이 없어도 DEVICE
        if (IntentGate.isAppCommand(goal)) return AiRoute.DEVICE
        // 1.0.99 — 짧은 구어체 기기·앱·화면·파일 조작 명령은 라우터 응답이 없어도 대화로 새지 않게 도구 루프로 보낸다
        if (IntentGate.decide(goal) == IntentGate.Gate.DEVICE) return AiRoute.DEVICE
        // 1.0.81 — 파일 생성·변환 요청은 라우터가 답하지 못해도 웹 검색·글쓰기로 새지 않고 파일 생성 경로로 보낸다
        if (FileExportIntent.isFileExportRequest(goal)) return AiRoute.FILE
        // 1.0.81 — 현재 화면/문서 맥락 요청("67페이지로 이동" · "지금 파일 열려있는데" · "이 화면 봐봐")은 기기 조작으로 보낸다
        if (IntentGate.isScreenContextRequest(goal)) return AiRoute.DEVICE
        val unlock = t.contains("잠금해제") || t.contains("잠금 해제") || t.contains("unlock") || t.contains("화면 열어") || t.contains("화면열어")
        if (unlock) {
            val device = listOf("휴대폰", "핸드폰", "스마트폰", "폰", "태블릿", "tablet").any { t.contains(it) }
            return if (device) AiRoute.REMOTE else AiRoute.DEVICE
        }
        val kind = listOf("휴대폰", "핸드폰", "스마트폰", "태블릿").any { t.contains(it) } &&
            listOf("열어", "틀어", "켜", "꺼", "보내", "찾아", "스크린샷", "볼륨", "와이파이", "알림").any { t.contains(it) }
        if (kind) return AiRoute.REMOTE
        return AiRoute.CHAT
    }

    /**
     * 라우터가 고른 경로를 사람이 읽는 "생각 과정" 한 줄로 만든다.
     * 1.0.96 — 사용자 문장을 통째로 따옴표로 되풀이하던 어색한 로그를 "요청 파악 · $what → ${route.label}" 로 간결하게 정리.
     */
    fun thoughtFor(route: AiRoute, goal: String): String {
        val what = when (route) {
            AiRoute.CHAT -> "실행할 조작은 없고 대화로 답하면 되는 말"
            AiRoute.DEVICE -> "이 태블릿을 직접 조작해 달라는 말"
            AiRoute.REMOTE -> "같은 계정의 다른 기기를 원격으로 조작해 달라는 말"
            AiRoute.CODING -> "코드를 만들어 주거나 고쳐 달라는 말"
            AiRoute.SEARCH -> "최신 정보를 웹에서 찾아야 하는 말"
            AiRoute.OPEN -> "특정 앱이나 화면을 열어 달라는 말"
            AiRoute.SCHEDULE -> "예약·일정을 등록해 달라는 말"
            AiRoute.FILE -> "PDF·문서 같은 실제 파일을 만들어 달라는 말"
            AiRoute.WRITING_BOX -> "하나의 글쓰기 박스로 보여 줄 글을 써 달라는 말"
            AiRoute.DEEP_RESEARCH -> "여러 자료를 깊이 조사해야 하는 말"
            AiRoute.DEEP_THINK -> "여러 관점으로 깊게 생각해야 하는 질문"
        }
        return "요청 파악 · $what → ${route.label}"
    }
}
