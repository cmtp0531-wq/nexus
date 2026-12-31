package com.nexus.agent.ai

/**
 * 1.0.52 — 한 마디를 **대화 / 태블릿 조작 / 애매함** 으로 가르는 첫 관문 (순수 로직 · 0ms).
 *
 * 예전에는 "정리해줘"·"다시"·"다음"·"만들" 같은 흔한 말이 하나만 있어도 화면을 읽고 단계별로 움직이는 느린 작업 경로로 갔다.
 * 확실한 것은 여기서 바로 정하고, [Gate.UNSURE] 만 가장 빠른 AI 에게 한 글자로 물어본다.
 */
object IntentGate {

    enum class Gate { CHAT, DEVICE, UNSURE }

    /** 기기·앱·화면을 가리키는 말 */
    private val deviceNouns = listOf(
        "화면", "어플", "앱", "설정", "태블릿", "휴대폰", "핸드폰", "알람", "타이머", "캘린더", "리마인더", "파일", "폴더", "다운로드", "사진첩", "갤러리",
        "스크린샷", "캡처", "배터리", "와이파이", "블루투스", "방해금지", "방해 금지", "볼륨", "소리", "밝기", "잠금", "버튼", "아이콘", "알림창", "알림", "홈으로", "홈 화면",
        "유튜브", "크롬", "네이버", "카톡", "카카오톡", "인스타", "넷플릭스", "멜론", "스포티파이", "지도", "문자", "메시지", "메모장", "삼성 노트", "삼성노트",
        "댓글", "영상", "동영상", "노래", "음악", "브라우저", "탭", "창", "계정", "로그인", "장바구니", "연락처", "카메라", "일정", "이름", "전화",
    )

    /** 화면·기기 말고는 쓸 일이 거의 없는 조작 동사 */
    private val hardVerbs = Regex(
        "눌러|누르고|클릭|탭해|터치해|스크롤|스와이프|드래그|캡처해|캡쳐해|스크린샷 ?찍|뒤로 ?가|뒤로가기|홈으로|홈 ?화면|화면 ?(?:꺼|켜|내려|올려|봐)|" +
            "(?:볼륨|소리|밝기) ?(?:좀 ?)?(?:올려|내려|키워|줄여|높여|낮춰|바꿔|꺼)|(?:와이파이|블루투스|비행기 ?모드|손전등|방해 ?금지) ?(?:좀 ?)?(?:켜|꺼)|" +
            "앱 ?(?:닫아|닫어|종료|꺼)|전화 ?(?:걸어|걸어줘|해|해줘)|알림 ?(?:읽어|읽어줘|확인해)"
    )

    /** 명령으로 끝나는 말 (기기를 가리키는 말과 함께일 때만 조작으로 본다) */
    private val commandEnd = Regex(
        "(?:열어|켜|꺼|틀어|재생해|멈춰|보내|전송해|삭제해|지워|설치해|저장해|옮겨|등록해|추가해|추가|맞춰|취소해|주문해|예약해|올려|내려|들어가|접속해|띄워|실행해|닫아|닫어|걸어|" +
            "바꿔|찾아|검색해|확인해|정리해|만들어|봐|읽어|써|적어|입력해|복사해|붙여넣어|다운받아|공유해)(?: ?(?:줘|주세요|줄래|줘요|봐|봐줘|놔|라|놔줘))?\\s*[.!~]*$"
    )

    /** 1.0.99 — 명사 없이 동사만 있는 짧은 구어체 화면 조작 명령 ("내려줘" · "입력해" · "복사해" · "붙여넣기" · "검색해줘" · "캡처해" · "옮겨줘") */
    private val bareScreenVerbs = Regex(
        "^(?:.{0,14}?\\s)?(?:눌러|눌러줘|누르|클릭|클릭해|스크롤|스크롤해|내려|내려줘|올려|올려줘|내리|올리|" +
            "입력해|복사해|붙여\\s?넣기|붙여\\s?넣어|캡처해|캡쳐해|검색해|옮겨|옮겨줘)(?:\\s?(?:줘|줘요|봐|봐줘|해|해줘|라|주세요))?\\s*[.!~]*$"
    )

    /** 1.0.99 — 이런 낱말이 있으면 "검색해줘" 라도 화면 조작이 아니라 웹 검색이다 */
    private val webSearchCues = listOf("날씨", "뉴스", "최신", "웹", "인터넷", "구글", "네이버", "환율", "주가", "정보", "자료", "논문", "검색어", "기사")

    /** 1.0.99 — 짧고 구어체인 화면 조작 명령인가 (명사 없이 동사만 있어도 DEVICE) */
    fun isShortScreenCommand(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty() || t.length > 24) return false
        if (webSearchCues.any { t.contains(it) }) return false
        return bareScreenVerbs.containsMatchIn(t)
    }

    /** 묻거나 설명·글을 바라는 말 — 답만 하면 된다 */
    private val answerEnd = Regex(
        "(?:뭐야|뭐지|뭔가요|뭐예요|무엇|왜|이유|어떻게|어떤|얼마나|누구|언제|어디|차이|의미|뜻|방법|할까|일까|좋을까|인가요|인가|나요|까요|을까|ㄹ까|은\\?|는\\?|\\?)|" +
            "(?:설명|추천|번역|요약|비교|계산|조언|해석|풀이|상담|칭찬|위로|응원|농담|얘기|이야기|알려|말해|가르쳐|골라|정해|지어|생각해)(?:해|하)? ?(?:줘|주세요|줄래|봐|봐줘|주라)?\\s*[.!~]*$"
    )
    private val hardChat = Regex("설명해|추천해|번역해|요약해|뜻이|의미가|차이가|차이점|조언|농담|어떻게 생각|왜 그|무슨 뜻")
    private val urlOrPath = Regex("https?://|www\\.|[A-Za-z]:\\\\|\\.(?:apk|pdf|docx?|xlsx?|pptx?|zip)\\b", RegexOption.IGNORE_CASE)
    private val sequence = Regex("(?:열어서|들어가서|켜서|눌러서|찾아서|검색해서|가서).*(?:줘|해|봐|놔)")

    /** 1.0.55 — "뒤에서 / 백그라운드로 / 숨겨서 / 따로 띄워서" 같은 백그라운드 실행 표현 */
    private val backgroundMarkers = listOf(
        "뒤에서", "백그라운드", "숨겨서", "숨기고", "숨긴 채", "따로 띄워", "따로 띄우", "따로 실행", "따로 돌려",
        "조용히 처리", "화면에 안 띄", "화면 안 띄", "화면에 띄우지", "안 띄우고", "몰래",
    )

    /** 백그라운드 표현과 함께 오면 조작 요청으로 보는 동사 */
    private val backgroundTaskVerbs = Regex(
        "해\\s*줘|해\\s*놔|해놔|해\\s*봐|시켜|처리|실행|열어|켜|꺼|틀어|눌러|누르|클릭|보내|전송|찾아|검색|확인|정리|수정|편집|입력|다운|올려|넣어|예약|주문|재생|띄워|띄우|돌려|작성|읽어|지워|삭제|설치|저장|공유|결제"
    )

    /** 1.0.102 — 명령형 조작 동사 (앱 이름·지시어와 함께 오면 웹 검색·대화가 아니라 기기 조작) */
    private val appCommandVerbs = Regex(
        "지워|지우|삭제|없애|제거해|제거|닫아|닫어|꺼줘|꺼 줘|켜줘|켜 줘|켜|꺼|열어|수정해|고쳐|비워|되돌려|취소해|멈춰|중단해|나가|저장해|보내|틀어|재생해|옮겨|바꿔|설치해|읽어|확인해|눌러|추가해|등록해|예약해"
    )

    /** 1.0.102 — 앱 이름·대상 낱말 (앱 문서·드라이브·메모·갤러리·사진·문자·설정 …) */
    private val appCommandTargets = listOf(
        "구글독스", "구글 독스", "독스", "구글드라이브", "구글 드라이브", "드라이브", "지메일", "gmail",
        "카톡", "카카오톡", "유튜브", "크롬", "인스타", "인스타그램", "메모", "노션", "갤러리", "사진첩", "사진",
        "문자", "메시지", "전화", "설정", "캘린더", "일정", "알람", "타이머", "넷플릭스", "스포티파이", "멜론", "지도",
        "네이버", "슬랙", "디스코드", "파일", "폴더", "다운로드", "문서", "시트", "슬라이드", "캔바", "음악", "영상", "동영상",
    )

    /** 1.0.102 — 직전 작업을 가리키는 지시어 ("아까 그 구글독스 지워" · "그거 삭제해" · "방금 그 메모 지워") */
    private val appCommandDeictics = listOf(
        "아까 그", "아까그", "방금 그", "방금그", "아까", "방금", "저거", "그거", "이거", "요거", "그 문서", "그 파일", "그 앱",
    )

    /** 1.0.102 — 질문형("구글 독스 문서 삭제 방법 알려줘" · "왜 안 돼?" · "뭐야?")은 조작 명령이 아니다 */
    private val appCommandQuestion = Regex("방법|알려|가르쳐|왜|뭐야|뭐지|뭔가요|뭐예요|어떻게|어떤|이유|팁|할 ?수 ?있|되나|돼\\s*\\?|나요|까요|\\?")

    /** 1.0.102 — 외부에서 파일·정보를 가져오는 요청(다운로드·검색·깃허브·웹 조회)은 앱 조작 명령으로 보지 않는다 */
    private val appCommandExternal = listOf(
        "깃허브", "깃헙", "github", "apk", "불러와", "불러오", "다운로드", "다운받", "웹에서", "인터넷", "사이트", "링크", "url", "검색", "조사", "알아봐",
    )

    /**
     * 1.0.102 — 앱 이름·지시어("아까 그" · "방금 그" · "저거" · "그거" · "이거") + 명령형 동사("지워" · "삭제해" · "없애" · "꺼줘" …) 요청인가.
     *  사용자 제보: "아까 그 구글독스 지워" → 라우터가 SEARCH 로 오판해 "구글 독스에서 삭제가 안 되는 문서는…" 웹 검색 결과를 답했다.
     *  이런 요청은 질문형이 아닌 한 절대 웹 검색(SEARCH)·대화(CHAT)로 보내지 않고 무조건 DEVICE(기기 조작)다.
     */
    fun isAppCommand(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return false
        if (appCommandQuestion.containsMatchIn(t)) return false
        if (appCommandExternal.any { t.contains(it) }) return false
        if (!appCommandVerbs.containsMatchIn(t)) return false
        return appCommandTargets.any { t.contains(it) } || appCommandDeictics.any { t.contains(it) }
    }

    /** "해 놔 / 찾아 놔" 같은 백그라운드 성격 어미 */
    private val backgroundEnding = Regex("(?:해|찾아|확인해|처리해|수정해|정리해|넣어|올려|돌려|해\\s*둬|해\\s*놔)\\s*놔")

    /**
     * 1.0.55 — 백그라운드 실행을 명시한 조작·웹·앱 요청인가.
     * "뒤에서 유튜브 틀어줘" / "백그라운드로 노션에 회의록 정리해줘" / "따로 띄워서 카톡 보내줘" 처럼
     * 백그라운드 표현이 조작 동사와 함께 오면 대화(Gate.CHAT)로 새지 않고 Gate.DEVICE 로 보낸다.
     */
    fun isBackgroundCommand(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return false
        if (backgroundEnding.containsMatchIn(t)) return true
        return backgroundMarkers.any { t.contains(it) } && backgroundTaskVerbs.containsMatchIn(t)
    }

    // 1.0.81 — 현재 화면·문서 맥락 요청: "67페이지로 이동" · "30쪽으로 가" · "지금 파일 열려있는데" · "이 화면 봐봐"
    private val pageNavRe = Regex(
        "(?:\\d{1,4}\\s*(?:페이지|쪽|장)|(?:페이지|쪽))\\s*(?:로|으로)?\\s*(?:이동|가|가봐|가줘|가 ?줘|넘겨|넘기|넘겨줘|열어|보여|보여줘|점프|이동해)" +
            "|(?:이동|넘겨|넘기|점프|가)\\s*(?:해|해줘|줘)?\\s*\\d{1,4}\\s*(?:페이지|쪽|장)"
    )
    private val screenContextWords = listOf(
        "이 화면", "지금 화면", "현재 화면", "지금 보고", "지금 보이는", "화면 봐", "화면봐", "봐봐",
        "지금 파일", "파일 열려", "파일열려", "열려있", "열려 있", "현재 문서", "이 문서", "지금 켜져", "지금 열려",
        "현재 페이지", "이 페이지", "지금 페이지",
    )

    /**
     * 1.0.81 — 지금 화면에 열린 파일·문서를 보고 조작해 달라는 요청인가.
     * 이런 요청은 절대 웹 검색(WebAnswer.needsSearch)으로 새지 않고 DEVICE(화면 읽기·조작)로 보낸다.
     */
    fun isScreenContextRequest(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return false
        // 웹페이지·인터넷 검색을 명시한 말은 화면 맥락이 아니다
        if (t.contains("웹페이지") || t.contains("인터넷") || t.contains("웹에서") || t.contains("검색해")) return false
        if (pageNavRe.containsMatchIn(t)) return true
        if (t.contains("파일") && (t.contains("열려") || t.contains("지금") || t.contains("보여") || t.contains("봐") || t.contains("읽"))) return true
        if (t.contains("문서") && (t.contains("열려") || t.contains("지금") || t.contains("봐") || t.contains("읽") || t.contains("이동"))) return true
        return screenContextWords.any { t.contains(it) }
    }

    fun decide(text: String, pendingDeviceWork: Boolean = false, recentFileWork: Boolean = false): Gate {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return Gate.CHAT
        // 1.0.100 — 직전에 실행되지 않고 남은 기기·파일 작업이 있을 때의 짧은 계속·확인 발화("계속" · "어" · "응" · "ㅇㅇ" · "진행해" · "해줘")는
        //           잡담(CHAT)이 아니라 그 작업을 이어 가는 기기 조작(DEVICE)이다
        if (pendingDeviceWork && com.nexus.agent.agent.DeviceHandoff.isContinuation(text)) return Gate.DEVICE
        // 1.0.99 — 강제 화면/도구 조작 호출어("/조작 …" · "!조작 …" · "조작: …" 등)는 항상 DEVICE(도구 실행)로 직결한다
        if (ForceDeviceCommand.isForced(text)) return Gate.DEVICE
        // 1.0.98 — 기기 안 파일 정리·분류·묶기·이동·이름 변경·폴더 생성·스캔 요청은 질문 형태여도 대화(CHAT)가 아니라 기기 파일 도구(DEVICE)로 보낸다
        if (FileOrganizeIntent.isRequest(text)) return Gate.DEVICE
        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령("코딩이면 무조건 넣어" · "개발한 거잖아 넣어")은
        //           "코딩"·"개발"·"앱"·"코드"·"게임" 낱말이 있어도 대화·코드 작성이 아니라 파일 이동(DEVICE)이다
        if (FileOrganizeIntent.isFollowUpMove(text, recentFileWork)) return Gate.DEVICE
        // 1.0.81 — "11장 pdf 만들어" 같은 실제 파일 생성·변환 요청은 기기 조작이 아니라 파일 생성 경로로 보낸다
        if (FileExportIntent.isFileExportRequest(text)) return Gate.CHAT
        // 1.0.81 — "67페이지로 이동" · "지금 파일 열려있는데" · "이 화면 봐봐" 는 현재 화면/문서 조작(DEVICE)이다
        if (isScreenContextRequest(text)) return Gate.DEVICE
        if (urlOrPath.containsMatchIn(t)) return Gate.DEVICE
        if (isBackgroundCommand(t)) return Gate.DEVICE
        // 1.0.102 — "아까 그 구글독스 지워" · "방금 그 메모 삭제해" 같은 앱 이름·지시어 + 명령형 동사 요청은 웹 검색·대화가 아니라 기기 조작(DEVICE)이다
        if (isAppCommand(text)) return Gate.DEVICE
        val asks = answerEnd.containsMatchIn(t)
        val noun = deviceNouns.any { t.contains(it) }
        val command = commandEnd.containsMatchIn(t)
        // "버튼을 누르면 왜 안 돼?" 처럼 묻는 말은 조작 단어가 있어도 명령이 아니다
        if (hardVerbs.containsMatchIn(t)) return if (asks && !command) Gate.UNSURE else Gate.DEVICE
        // 1.0.99 — 명사 없는 짧은 구어체 화면 조작 명령("내려줘" · "입력해" · "복사해" · "붙여넣기" · "검색해줘" · "캡처해" · "옮겨줘")도 DEVICE
        if (isShortScreenCommand(t)) return if (asks && !command) Gate.UNSURE else Gate.DEVICE
        if (sequence.containsMatchIn(t) && noun) return Gate.DEVICE
        if (noun && command) return if (hardChat.containsMatchIn(t)) Gate.UNSURE else Gate.DEVICE
        if (noun) return if (asks) (if (t.contains("일정") || t.contains("배터리") || t.contains("파일")) Gate.UNSURE else Gate.CHAT) else Gate.UNSURE
        // 기기를 가리키는 말이 없다: 묻거나 글을 바라면 대화, 짧은 조작 말만 있으면 애매함
        if (asks) return Gate.CHAT
        if (Regex("^(?:앱|이거|그거|저거|여기|거기|다음|이전|멈춰|다시|찾아|확인|지워|꺼|켜|열어)").containsMatchIn(t) && t.length <= 14) return Gate.UNSURE
        if (Regex("(?:열어|켜|꺼|틀어|재생|설치|보내|전송|삭제|저장)").containsMatchIn(t)) return Gate.UNSURE
        return Gate.CHAT
    }

    /** 분류 AI 가 제때 답하지 못했을 때의 결정 */
    fun fallback(text: String): Gate {
        val t = text.trim().lowercase()
        if (isAppCommand(text)) return Gate.DEVICE
        return if (commandEnd.containsMatchIn(t) || deviceNouns.any { t.contains(it) } && !answerEnd.containsMatchIn(t)) Gate.DEVICE else Gate.CHAT
    }

    /** 출처를 모아 보고서를 써야 하는 요청인가. "비교"·"자세히"·"원인" 만으로는 느린 심층 조사로 보내지 않는다 */
    fun wantsResearch(text: String): Boolean {
        val t = text.lowercase()
        return listOf(
            "조사", "리서치", "research", "논문", "문헌", "선행연구", "선행 연구", "출처", "참고문헌", "근거 자료", "자료 찾", "자료를 찾", "자료 모", "심층",
            "통계 자료", "시장 현황", "시장 분석", "동향", "보고서 형식", "학술", "교차 검증",
        ).any { t.contains(it) }
    }

    const val CLASSIFY_LIMIT_MS = 1_200L

    /** 1.0.58 — 의도 분류 AI 에 함께 넘기는 직전 대화 턴 수 */
    const val CLASSIFIER_CONTEXT_TURNS = 2

    fun classifierSystem(): String =
        "You route requests for an Android tablet assistant. Reply with exactly ONE letter.\n" +
            "D = the user wants the tablet or an app operated (open, tap, play, send, change a setting, find a file, alarm, calendar).\n" +
            "S = needs fresh facts from the web.\nC = code, app, game or web page must be built or fixed.\nW = a piece of writing must be produced.\n" +
            "T = everything else: talk, questions, explanations, advice, translation, calculation.\n" +
            "Previous conversation is given only as context for follow-up messages such as 'do that', 'continue', 'why', 'number 2'.\n" +
            "No other text."

    /**
     * 1.0.58 — "그거 해줘"·"계속" 같은 후속 말이 엉뚱하게 분류되지 않도록 직전 2턴 요약을 함께 넘기는 분류용 입력.
     * [recentTurns] 는 (화자, 내용) 목록 — 화자가 "사용자"/"user" 면 User, 아니면 Assistant 로 적는다.
     */
    fun classifierUser(goal: String, recentTurns: List<Pair<String, String>> = emptyList()): String {
        val g = goal.trim().take(600)
        if (recentTurns.isEmpty()) return g
        val ctx = recentTurns.takeLast(CLASSIFIER_CONTEXT_TURNS).joinToString("\n") { (who, text) ->
            val speaker = who.trim().let { if (it == "사용자" || it.equals("user", true)) "User" else "Assistant" }
            speaker + ": " + text.replace(Regex("\\s+"), " ").trim().take(220)
        }
        return "Previous conversation (context only):\n$ctx\n\nCurrent user message: $g"
    }


    /** 분류 AI 의 답 한 글자. 알 수 없으면 null */
    fun parseLetter(reply: String): Char? =
        reply.trim().uppercase().firstOrNull { it.isLetter() }?.takeIf { it in "DSCWT" && reply.trim().length <= 12 }
}
