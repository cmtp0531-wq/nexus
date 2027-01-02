package com.nexus.agent.ai

/**
 * 1.0.47 — 초고속 의도 분류기 + 분야별 스마트 모델 배정 (Android 의존성 없는 순수 로직).
 *
 * 사용자 요청을 가장 빠르게 ① 일반 소통(SMALL_TALK) ② 업무·검색·학습(WORK) ③ 코딩·게임·웹 제작(CODING)
 * ④ 글쓰기·문서(WRITING) 로 나눈다.
 *  - SMALL_TALK: 등록된 활성 모델 중 가장 빠른 경량 모델(Cerebras → Groq → Gemini Flash-Lite → …)을 맨 앞으로
 *  - WORK: Gemini 최우선
 *  - CODING: Claude · ChatGPT(OpenAI GPT) 최우선, 그다음 Codestral·DeepSeek·Gemini 상위.
 *            Llama 4 Scout·Flash-Lite·8B 같은 경량/비전 모델은 코딩 주력에서 제외(맨 끝)
 *  - WRITING: ChatGPT(GPT) · Claude 최우선
 */
enum class IntentKind(val label: String) {
    SMALL_TALK("일반 소통"),
    WORK("업무·검색·학습"),
    CODING("코딩·게임 제작"),
    WRITING("글쓰기·문서"),
    /** 1.0.54 — 화면 조작: 정적 속도 등급 + 실측 지연(ewmaMs)으로 가장 빠른 모델을 쓴다 */
    DEVICE("화면 조작"),
    /** 1.0.120 — 상위(생각): 체크리스트 계획·막힌 상황 복구·최종 보고 판단은 최상위 온라인 모델(fast=false)이 맡는다 */
    PLAN("계획·복구"),
    UNKNOWN("미정"),
}

/**
 * 1.0.49 — 2단계 협업 라우팅의 목적 분류.
 *  - [CHAT]: 가장 빠른 FAST 모델로 1~3문장 즉답
 *  - [RESEARCH]: 웹 검색 + 자료조사 특화 모델 + 4단 상세 보고서 형식
 *  - [CODING]: 실행 가능한 완결형 아티팩트
 *  - [WRITING]: 톤·구조를 갖춘 글쓰기
 *  - [LEARNING]: 소크라테스식 단계별 학습 코치
 */
enum class PromptPurpose(val key: String, val label: String) {
    CHAT("chat", "일반 대화"),
    RESEARCH("research", "자료조사·리서치"),
    CODING("coding", "코딩·제작"),
    WRITING("writing", "글쓰기"),
    LEARNING("learning", "학습"),
}

/** 분류기 응답(JSON/한 단어)을 IntentKind 로 바꾼다 */
object FastIntentRouter {

    const val CLASSIFIER_MAX_TOKENS = 24
    const val CLASSIFIER_TIMEOUT_MS = 650L

    /** 규칙 기반 분류에 쓰는 키워드들 */
    private val codingWords = listOf(
        "코드", "코딩", "프로그램", "함수", "클래스", "html", "css", "javascript", "js", "typescript", "tsx", "jsx",
        "react", "three.js", "threejs", "webgl", "canvas", "캔버스", "게임", "만들어", "구현", "버그", "오류 고쳐",
        "아티팩트", "알고리즘", "파이썬", "python", "java", "자바", "코틀린", "kotlin", "앱", "웹사이트", "사이트",
        "landing", "api", "sql", "스크립트", "마인크래프트", "fps", "rpg", "시뮬레이션", "3d", "쉐이더", "shader",
        "code", "debug", "refactor", "fix this", "에서 오류", "실행했을 때", "런타임",
    )
    private val writingWords = listOf(
        "글", "에세이", "독후감", "감상문", "보고서", "기사", "대본", "시나리오", "편지", "메일", "이메일",
        "자기소개서", "소설", "시 ", "운문", "카피", "슬로건", "요약해서 써", "다듬어", "첨삭", "문장", "문단",
        "블로그", "포스팅", "발표문", "연설", "초안", "작성해", "써 줘", "써줘", "글쓰기", "essay", "write ",
    )
    private val workWords = listOf(
        "검색", "찾아", "알아봐", "조사", "리서치", "연구", "정리", "비교", "분석", "요약", "번역", "계산",
        "설명", "가르쳐", "공부", "학습", "시험", "문제", "숙제", "과제", "일정", "예약", "알림", "메시지 보내",
        "화면", "켜줘", "열어", "실행", "클릭", "설정", "날씨", "뉴스", "주가", "환율", "최신", "언제", "어디",
        "얼마", "누가", "왜 ", "어떻게", "추천", "계획", "루틴", "확인해", "정리해", "search", "what is", "how to",
    )
    private val smallTalkWords = listOf(
        "안녕", "하이", "반가", "고마워", "고맙", "감사", "미안", "ㅋㅋ", "ㅎㅎ", "ㅇㅋ", "ㅇㅇ", "응", "어", "맞아",
        "그렇지", "좋아", "최고", "바보", "심심해", "뭐해", "잘 자", "잘자", "굿나잇", "굿모닝", "사랑", "힘들어",
        "귀여워", "멋있", "웃겨", "배고파", "피곤", "hi", "hello", "hey", "thanks", "thx", "lol", "ok", "okay",
        "good night", "morning",
    )

    /**
     * 1.0.52 — 인사·감정 표현이 들어 있는가. "어"·"응"·"hi"·"ok" 같은 짧은 말은 **단어로 떨어져 있을 때만** 인정한다
     * ("어디"·"영어"·"this"·"tokyo" 가 잡담으로 잘못 분류되던 문제)
     */
    private fun hasSmallTalk(low: String): Boolean {
        val tokens = low.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.toSet()
        return smallTalkWords.any { w ->
            if (w.length <= 2 || w.all { it in 'a'..'z' }) w in tokens || (w.first() in 'ㄱ'..'ㅎ' && low.contains(w)) else low.contains(w)
        }
    }

    /** 1.0.98 — 기기 안 파일 정리·분류·이동·이름 변경·폴더 생성·스캔 요청인가 (AiRoute.CHAT·runChat 으로 보내면 안 된다) */
    fun isFileOrganizeRequest(text: String): Boolean = FileOrganizeIntent.isRequest(text)

    /** 규칙만으로 빠르게 분류한다 (0ms · 네트워크 없음). 애매하면 UNKNOWN. */
    fun classifyByRules(text: String, pendingDeviceWork: Boolean = false, recentFileWork: Boolean = false): IntentKind {
        val g = text.trim()
        if (g.isEmpty()) return IntentKind.SMALL_TALK
        val low = g.lowercase()
        // 1.0.100 — 직전 미완료 기기·파일 작업 뒤의 짧은 계속·확인 발화("계속"·"어"·"응"·"진행해")는 잡담(SMALL_TALK)이 아니라 기기 조작(DEVICE)이다
        if (pendingDeviceWork && com.nexus.agent.agent.DeviceHandoff.isContinuation(g)) return IntentKind.DEVICE
        // 1.0.99 — 강제 조작 호출어("/조작 …" 등)는 항상 화면 조작(DEVICE)이다 — 잡담·코딩·업무로 새지 않는다
        if (ForceDeviceCommand.isForced(g)) return IntentKind.DEVICE
        // 1.0.98 — 파일 정리·분류·이동·이름 변경·폴더 생성·스캔 요청은 짧게 써도 잡담(SMALL_TALK)·코딩(CODING)이 아니라 업무(도구 실행)다
        if (FileOrganizeIntent.isRequest(g)) return IntentKind.WORK
        // 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령("코딩이면 무조건 넣어" · "개발한 거잖아 넣어")은
        //           "코딩" 키워드로 CODING 이 되지 않고 파일 도구(DEVICE)로 간다
        if (FileOrganizeIntent.isFollowUpMove(g, recentFileWork)) return IntentKind.DEVICE
        // 1.0.102 — "아까 그 구글독스 지워" 같은 앱 이름·지시어 + 명령형 동사 요청은 웹 검색·대화·코딩이 아니라 기기 조작(DEVICE)
        if (IntentGate.isAppCommand(g)) return IntentKind.DEVICE
        // 1) 코딩 — 코드 펜스·태그·명확한 제작 키워드
        if (g.contains("```")) return IntentKind.CODING
        if (Regex("(?i)<(html|!doctype|div|canvas|script)\\b").containsMatchIn(g)) return IntentKind.CODING
        if (Regex("(?i)\\b(function|const |let |class [A-Z]|import |def |public static void|fun main)\\b").containsMatchIn(g)) {
            return IntentKind.CODING
        }
        // 2) 글쓰기 — "시"·"글" 같은 한 글자 오탐을 막기 위해 '써줘/작성'과 함께일 때만 강한 신호
        val strongWrite = listOf("독후감", "감상문", "에세이", "보고서", "자기소개서", "발표문", "대본", "시나리오", "첨삭", "글쓰기", "블로그", "포스팅", "기사 써", "메일 써", "편지 써")
        if (strongWrite.any { low.contains(it) }) return IntentKind.WRITING
        // 1.0.47 — 그래프·차트·도표·시각화·시뮬레이션·포물선·파동·SVG 는 코딩/잡담이 아니라 업무·학습(일반 채팅 + RICH_FORMAT_GUIDE)으로
        val graphWords = listOf("그래프", "차트", "도표", "시각화", "시뮬레이션", "포물선", "파동", "svg", "x축", "y축", "graph", "chart", "plot")
        if (graphWords.any { low.contains(it) }) return IntentKind.WORK
        // 3) 코딩 키워드 (강한 것 우선)
        val strongCode = listOf("코딩", "코드", "html", "javascript", "typescript", "react", "three.js", "threejs", "webgl", "canvas", "게임", "프로그램", "앱 만들어", "웹사이트", "사이트 만들어", "버그", "아티팩트", "python", "파이썬", "자바", "java", "kotlin", "코틀린", "마인크래프트", "3d")
        if (strongCode.any { low.contains(it) }) return IntentKind.CODING
        // 1.0.99 — 짧은 구어체 기기·앱·화면·파일 조작 명령("와이파이 꺼" · "밝기 올려" · "앱 닫아" · "눌러줘" · "내려줘" · "이름 바꿔" …)은
        //          12자 이하라는 이유로 잡담(SMALL_TALK)으로 떨어지지 않게 기기 조작(DEVICE)으로 분류한다
        if (IntentGate.decide(g) == IntentGate.Gate.DEVICE) return IntentKind.DEVICE
        // 4) 일반 소통 (짧고 인사·감정 위주)
        if (g.length <= 30 && hasSmallTalk(low) && !workWords.any { low.contains(it) }) return IntentKind.SMALL_TALK
        if (g.length <= 12 && !workWords.any { low.contains(it) } && !writingWords.any { low.contains(it) }) return IntentKind.SMALL_TALK
        // 5) 글쓰기 (약한 신호 — 요청 형태일 때)
        if ((low.contains("써줘") || low.contains("써 줘") || low.contains("작성") || low.contains("write ")) &&
            (low.contains("글") || low.contains("문서") || low.contains("메일") || low.contains("편지") || low.contains("요약") || low.contains("카피"))
        ) return IntentKind.WRITING
        // 6) 업무·검색·학습
        if (workWords.any { low.contains(it) }) return IntentKind.WORK
        if (g.endsWith("?")) return IntentKind.WORK
        return if (g.length <= 20) IntentKind.SMALL_TALK else IntentKind.UNKNOWN
    }

    // ─────────── 1.0.49 — 목적별 초고속 로컬 분류 (0ms) ───────────
    private val researchCues = listOf(
        "조사", "리서치", "research", "분석", "비교", "통계", "자료", "트렌드", "현황", "전망", "원인", "영향",
        "사례", "근거", "출처", "심층", "자세히", "깊게", "알아봐", "찾아봐", "검색해", "최신", "뉴스", "동향",
        "장단점", "리스크", "전략", "벤치마크", "시장", "산업", "정책", "이슈", "논문", "자료조사", "인사이트",
    )
    private val learningCues = listOf(
        "가르쳐", "학습", "공부", "원리", "개념", "문제 풀", "풀이", "힌트", "단계별로", "퀴즈", "복습", "암기", "시험 대비", "소크라테스",
    )
    /** 1.0.129 — 진짜 학습 코치 신호(개념 설명·문제 힌트·퀴즈). "공부" 단독으로는 학습 코치를 강제하지 않는다 */
    private val strongLearningCues = listOf(
        "가르쳐", "원리", "개념", "문제 풀", "풀이", "힌트", "단계별로", "퀴즈", "복습", "암기", "소크라테스",
    )
    private val clockSpanRe = Regex("\\d{1,2}\\s*시")

    /**
     * 1.0.129 — 시간 계산·가용 시간·일정 배분 질문인가.
     *  "공부"·"시험"·"테스트" 같은 단어가 섞여 있어도 시간을 세는 질문이면 소크라테스 학습 코치(runLearning ·
     *  스스로 생각해 보기)로 보내지 않고 똑똑한 일반 일정 분석 경로로 보낸다.
     *  단, 개념 설명·문제 힌트·퀴즈 같은 진짜 학습 요청(strongLearningCues)이 있으면 false 를 돌려 기존 학습 흐름을 유지한다.
     */
    fun isTimePlanningQuestion(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        val low = t.lowercase()
        if (strongLearningCues.any { low.contains(it) }) return false
        val clockSpan = clockSpanRe.containsMatchIn(t) || t.contains("부터") || t.contains("까지")
        val durationAsk = t.contains("몇 시간") || t.contains("시간 얼마나") || t.contains("시간이 얼마나") ||
            (t.contains("시간") && (t.contains("있는지") || t.contains("있나") || t.contains("있어") || t.contains("남") || t.contains("분석") || t.contains("계산") || t.contains("정리")))
        val avail = t.contains("가능") || t.contains("괜찮") || t.contains("쉬고") || t.contains("오케이") || t.contains("공부")
        val planWord = t.contains("공부") || t.contains("계획") || t.contains("타임라인") || t.contains("일정") || t.contains("배분")
        return durationAsk || (clockSpan && avail) || (clockSpan && planWord)
    }
    private val writingCues = listOf(
        "글 써", "글써", "써줘", "써 줘", "작성해", "에세이", "독후감", "감상문", "기사", "대본", "시나리오", "편지", "메일", "자기소개서", "소설", "블로그", "발표문", "연설", "첨삭", "다듬어",
    )

    /**
     * 1.0.49 — 초고속 목적 판별 (규칙 기반 0ms · 순수 Kotlin · 단위 테스트 대상).
     * [abilities] 에 명시적으로 켜진 능력이 있으면 그 목적을 최우선한다.
     */
    fun classifyPurpose(text: String, abilities: Set<String> = emptySet(), intent: IntentKind? = null): PromptPurpose {
        val g = text.trim()
        if (g.isEmpty()) return PromptPurpose.CHAT
        val low = g.lowercase()
        // 1.0.81 — "11장 pdf 만들어" · "이거 pdf로 만들어" 같은 실제 파일 생성·변환 요청은
        //          심층리서치(검색) 능력이 켜져 있어도 웹 검색 목적이 아니라 문서 작성(파일 생성)이다
        if (FileExportIntent.isFileExportRequest(g)) return PromptPurpose.WRITING
        val ab = abilities.map { it.trim().lowercase() }.toSet()
        if (ab.any { it in setOf("research", "deep", "search", "심층리서치", "검색") }) return PromptPurpose.RESEARCH
        if (ab.any { it in setOf("coding", "code", "코딩") }) return PromptPurpose.CODING
        if (ab.any { it in setOf("writing", "글쓰기") }) return PromptPurpose.WRITING
        if (ab.any { it in setOf("learning", "학습") }) return PromptPurpose.LEARNING
        if (g.contains("```") || Regex("(?i)<(html|!doctype|div|canvas|script)\\b").containsMatchIn(g)) return PromptPurpose.CODING
        val r = intent ?: classifyByRules(g)
        if (r == IntentKind.CODING) return PromptPurpose.CODING
        // 1.0.129 — 시간 계산·가용 시간·일정 배분 질문은 "공부"·"분석" 단어가 있어도 학습 코치·자료조사로 보내지 않는다
        val timePlan = isTimePlanningQuestion(g)
        // 강한 자료조사 신호 (단순 인사·짧은 잡담에는 오탐되지 않게)
        if (researchCues.any { low.contains(it) } && !timePlan) return PromptPurpose.RESEARCH
        if (learningCues.any { low.contains(it) } && !timePlan) return PromptPurpose.LEARNING
        if (r == IntentKind.WRITING || writingCues.any { low.contains(it) }) return PromptPurpose.WRITING
        return PromptPurpose.CHAT
    }

    /** 분류기가 돌려준 짧은 응답을 IntentKind 로 해석한다 */
    fun parseClassifierReply(reply: String): IntentKind {
        val t = reply.trim().uppercase()
        return when {
            t.contains("CODING") || t.contains("코딩") || t.contains("CODE") -> IntentKind.CODING
            t.contains("WRITING") || t.contains("글쓰기") || t.contains("WRITE") -> IntentKind.WRITING
            t.contains("WORK") || t.contains("업무") || t.contains("검색") -> IntentKind.WORK
            t.contains("SMALL") || t.contains("CHAT") || t.contains("소통") || t.contains("잡담") -> IntentKind.SMALL_TALK
            else -> IntentKind.UNKNOWN
        }
    }

    /** 경량 분류기용 시스템 프롬프트 (한 단어만 답하게 한다) */
    fun classifierSystem(): String =
        "You are an intent classifier. Reply with exactly ONE word: SMALL_TALK, WORK, CODING, or WRITING.\n" +
            "SMALL_TALK = greetings, chit-chat, emotions. WORK = search, study, office, device control. " +
            "CODING = write/fix code, games, websites, artifacts. WRITING = essays, reports, emails, scripts."

    /** 1.0.52 — 모델 이름을 -·/·.·: 로 나눈 조각에 이 말이 있는가 ("gemini"·"minimax" 가 "mini" 로 잡히지 않게) */
    private fun hasPart(modelId: String, vararg words: String): Boolean {
        val parts = modelId.lowercase().split('-', '/', '.', ':', '_', '@').toSet()
        return words.any { it in parts }
    }

    /** 모델이 가장 빠른 경량 모델인지 점수(높을수록 빠름) — Cerebras → Groq → Gemini Flash-Lite → Flash → Mini/Haiku/Instant */
    fun speedScore(providerId: String, modelId: String): Int {
        val p = providerId.trim().lowercase()
        val m = modelId.trim().lowercase()
        var s = 0
        when (p) {
            "cerebras" -> s += 220
            "groq" -> s += 120
            "gemini" -> s += 40
            "openai", "anthropic", "mistral", "deepseek", "zai" -> s += 20
            "openrouter" -> s += 10
            "nvidia" -> s += 15
            else -> s += 0
        }
        if (m.contains("flash-lite")) s += 60
        else if (m.contains("flash")) s += 40
        if (m.contains("instant") || m.contains("8b")) s += 55
        else if (hasPart(m, "lite", "nano", "small", "mini", "haiku", "scout")) s += 30
        if (m.contains("oss-20b") || m.contains("20b") || m.contains("7b") || m.contains("12b") || m.contains("3b") || m.contains("1b")) s += 25
        if (hasPart(m, "pro", "opus", "sonnet", "fable", "r1", "reasoner", "reasoning", "thinking", "max")) s -= 45
        if (m.contains("coder") || m.contains("codestral")) s -= 10
        return s
    }

    /**
     * 1.0.59 — 일반 대화(SMALL_TALK) 모델 점수: 속도 중심이되, 한국어 일반 대화 이해력이 약한
     * groq 오픈소스 모델(gpt-oss·qwen)이 매번 1순위로 잡히지 않도록 감점해 Gemini Flash-Lite·Flash·gpt-4o-mini 등과 균형을 맞춘다.
     */
    fun smallTalkScore(item: ChainItem): Int {
        val p = item.providerId.trim().lowercase()
        val m = item.modelId.trim().lowercase()
        var s = speedScore(p, m)
        if (p == "groq" && (m.contains("gpt-oss") || m.contains("qwen"))) s -= 50
        // 1.0.61 — groq 대형 llama(오픈소스)는 맥락·눈치 파악이 약해 선톡·일반 대화 1순위로 쏠리지 않게 감점한다.
        //          llama-3.1-8b-instant 같은 초경량 instant 모델은 기존처럼 빠른 축으로 남긴다.
        if (p == "groq" && m.contains("llama") && !m.contains("instant")) s -= 55
        return s
    }

    /** 가장 빠른 모델을 고른다 (등록된 후보 중) */
    fun fastest(items: List<ChainItem>): ChainItem? =
        items.maxByOrNull { speedScore(it.providerId, it.modelId) }

    /**
     * 1.0.98 — 일반 gemma 계열인가 (gemma-3·gemma-4 등 · codegemma 는 코딩 특화 모델이라 제외).
     * 사용자 제보: Claude·GPT·Gemini Pro 가 없거나 한도에 걸리면 일반 gemma 가 코딩 1순위로 올라왔다.
     */
    fun isPlainGemma(providerId: String, modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        return m.contains("gemma") && !m.contains("codegemma")
    }

    /** 1.0.98 — 코딩에서 일반 gemma·소형 모델을 제외한다 (활성 모델이 전부 일반 gemma 뿐인 극단적 경우에는 원래 목록을 유지) */
    fun dropPlainGemma(items: List<ChainItem>): List<ChainItem> {
        val kept = items.filterNot { isPlainGemma(it.providerId, it.modelId) }
        return kept.ifEmpty { items }
    }

    /**
     * 1.0.98 — CODING 전용 최상위 모델 등급 (낮을수록 우선 · 순수 로직):
     *  0 = Claude (Opus · Sonnet 등 claude)
     *  1 = OpenAI GPT 상위 (GPT-5.x · o-series · Codex · GPT-4o/4.1 · ChatGPT · mini/nano 제외)
     *  2 = Gemini Pro (gemini-*-pro · gemma 제외)
     *  3 = DeepSeek · Qwen (Coder 포함) · Codestral · Devstral · 코딩 특화 모델
     *  4 = 기타 일반 모델
     *  9 = 저성능 소형 모델 · 일반 gemma (후보에서 제외)
     */
    fun codingTier(item: ChainItem): Int {
        val p = item.providerId.trim().lowercase()
        val m = item.modelId.trim().lowercase()
        if (isPlainGemma(p, m)) return 9
        if (isWeakSmallModel(p, m)) return 9
        if (isClaude(item)) return 0
        if (isGptTop(item)) return 1
        if (isGemini(item) && hasPart(m, "pro")) return 2
        if (isDeepCoder(item)) return 3
        return 4
    }

    /** 1.0.98 — OpenAI GPT 상위 모델인가 (GPT-5.x · o-series · Codex · GPT-4o/4.1 · ChatGPT, 경량 mini/nano 제외) */
    private fun isGptTop(item: ChainItem): Boolean {
        if (!isGpt(item)) return false
        val m = item.modelId.trim().lowercase()
        if (Regex("(^|[/\\-_.:])(mini|nano|small|tiny|instant)([/\\-_.:]|$)").containsMatchIn(m)) return false
        if (m.contains("gpt-5") || m.contains("gpt-6") || m.contains("gpt-4.1") || m.contains("gpt-4o") || m.contains("gpt-4-turbo") || m.contains("chatgpt")) return true
        return Regex("(^|[/\\-_.:])(o1|o3|o4|o5|codex)").containsMatchIn(m) || m.contains("codex")
    }

    /**
     * 1.0.98 — CODING 전용 최상위 우선 정렬:
     *  Claude (Opus/Sonnet) → OpenAI GPT 상위 (GPT-5.x / o-series / Codex) → Gemini Pro → DeepSeek / Qwen Coder / Codestral / Devstral → 기타.
     *  일반 gemma 와 저성능 소형 모델은 후보에서 빼되, 활성 모델이 전부 일반 gemma 뿐인 극단적 경우에는 최후 폴백으로 남긴다.
     */
    fun orderCoding(items: List<ChainItem>): List<ChainItem> {
        if (items.size <= 1) return items
        val noWeak = dropWeakSmall(items)
        val noGemma = dropPlainGemma(noWeak)
        return noGemma.sortedWith(compareBy<ChainItem> { codingTier(it) })
    }

    /** 이 모델이 경량/비전 모델이라 코딩 주력에서 빼야 하는지 (Llama 4 Scout·Flash-Lite·Haiku·Mini·8B…) */
    fun isLightweightCodingWeak(providerId: String, modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        val p = providerId.trim().lowercase()
        // 1.0.98 — 일반 gemma 계열(gemma-3·gemma-4 … · codegemma 제외)은 코딩 주력에서 제외
        if (isPlainGemma(p, m)) return true
        // 1.0.52 — 속도만 빠른 서버라도 큰 모델(gpt-oss-120b · Qwen3 235B · GLM · Kimi)은 코딩을 맡길 만하다
        val big = m.contains("120b") || m.contains("235b") || m.contains("480b") || m.contains("glm-") || m.contains("kimi") || m.contains("coder")
        if (p == "groq" || p == "cerebras") return !big
        if (m.contains("flash-lite")) return true
        return hasPart(m, "scout", "maverick", "haiku", "mini", "nano", "instant", "flash", "flashx", "small", "1b", "3b", "4b", "7b", "8b", "12b", "20b") && !m.contains("coder") && !m.contains("devstral")
    }

    private fun isGemini(item: ChainItem): Boolean {
        val p = item.providerId.lowercase()
        val m = item.modelId.lowercase()
        return p == "gemini" || m.contains("gemini")
    }

    private fun isClaude(item: ChainItem): Boolean = CodingRouting.isClaude(item)

    private fun isGpt(item: ChainItem): Boolean {
        val p = item.providerId.lowercase()
        val m = item.modelId.lowercase()
        // gpt-oss 는 공개 소형 모델이라 ChatGPT(GPT) 급으로 치지 않는다
        if (m.contains("gpt-oss")) return false
        return p == "openai" || m.contains("gpt-") || m.contains("chatgpt") || m.startsWith("openai/")
    }

    private fun isDeepCoder(item: ChainItem): Boolean {
        val m = item.modelId.lowercase()
        return CodingRouting.isCodingModel(m) || m.contains("deepseek") || m.contains("qwen") || m.contains("codestral") || m.contains("devstral")
    }

    /**
     * 분류 결과에 맞춰 후보 순서를 재정렬한다 (안정 정렬 · 같은 그룹 안 원래 순서 유지).
     */
    fun order(items: List<ChainItem>, intent: IntentKind): List<ChainItem> {
        if (items.size <= 1 || intent == IntentKind.UNKNOWN) return items
        fun tier(item: ChainItem): Int = when (intent) {
            IntentKind.SMALL_TALK -> -smallTalkScore(item)
            IntentKind.WORK -> when {
                isGemini(item) && !hasPart(item.modelId, "pro") -> 0
                isGemini(item) -> 1
                else -> 2
            }
            IntentKind.CODING -> {
                val weak = isLightweightCodingWeak(item.providerId, item.modelId)
                when {
                    weak -> 9
                    isClaude(item) -> 0
                    isGpt(item) -> 1
                    isDeepCoder(item) -> 2
                    isGemini(item) && hasPart(item.modelId, "pro") -> 3
                    isGemini(item) -> 4
                    else -> 5
                }
            }
            IntentKind.WRITING -> when {
                isGpt(item) -> 0
                isClaude(item) -> 1
                isGemini(item) && hasPart(item.modelId, "pro") -> 2
                isGemini(item) -> 3
                else -> 4
            }
            // 1.0.54 — 화면 조작: 기본은 정적 속도 등급 순. 실측 지연까지 반영하는 정밀 정렬은 [orderDevice] 가 한다
            IntentKind.DEVICE -> -speedScore(item.providerId, item.modelId)
            // 1.0.120 — 상위(생각): 최상위 추론 모델(Gemini Pro → Claude → GPT → Flash) 순
            IntentKind.PLAN -> premiumTier(item)
            IntentKind.UNKNOWN -> 0
        }
        return items.sortedWith(compareBy<ChainItem> { tier(it) })
    }

    /**
     * 1.0.54 — 화면 조작(DEVICE) 초고속 정렬 (순수 로직 · 0ms).
     * 정적 속도 등급([speedScore]) + 실측 지연([ewmaMs]: 빠를수록 가점, 2.5초 넘으면 감점) + 최근 느렸던 모델
     * ([slowUntil]) 후순위를 합쳐 가장 빠른 모델을 맨 앞으로 보낸다.
     * [visionFirst] 가 true(스크린샷을 첨부하는 스텝)면 비전 모델을 먼저 둔다 — 비전 모델이 실패하면 텍스트 모델이 폴백으로 남는다.
     */
    /**
     * 1.0.85 — 기기 조작(화면 조작)에 부적합한 소형·저능 모델인가 (예: allam-2-7b · 1~9B 소형 · tiny/lfm).
     *  "계획은 잘 세우는데 클릭이 안 돼" — 소형 모델이 화면 조작 스텝을 맡으며 느리고 정확도도 떨어지던 문제를 막는다.
     */
    fun isWeakSmallDeviceModel(providerId: String, modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        val p = providerId.trim().lowercase()
        if (m.contains("allam")) return true
        // Gemini Flash·Flash-Lite 는 작은 파라미터라도 화면 조작 비전 성능이 좋으므로 제외
        if (p == "gemini" || m.contains("gemini")) return false
        if (Regex("(^|[/\\-_.:])(1b|2b|3b|4b|7b|8b|9b|12b)([/\\-_.:]|$)").containsMatchIn(m)) return true
        if (m.contains("tiny") || m.contains("lfm") || m.contains("smollm") || m.contains("phi-3-mini")) return true
        return false
    }

    /** 1.0.85 — Gemini Flash 계열(빠르고 똑똑한 비전 모델)인가 — 화면 조작 최우선 */
    fun isGeminiFlashFast(item: ChainItem): Boolean {
        val p = item.providerId.trim().lowercase()
        val m = item.modelId.trim().lowercase()
        val gemini = p == "gemini" || m.contains("gemini")
        return gemini && m.contains("flash") && !m.contains("lite")
    }

    /**
     * 1.0.85 — 기기 조작 전용 모델 등급 (낮을수록 우선 · 순수 로직):
     *  0 = Gemini Flash 계열 (화면 조작 주력 — 빠른 비전 고지능)
     *  1 = 빠른 비전·고지능 모델 (Flash-Lite · GPT mini/4o · Claude Haiku · Llama 비전 등)
     *  2 = 기타 일반 모델 (텍스트 전용 포함)
     *  3 = 소형·저능 모델 (allam-2-7b 등) — 화면 조작에서 뒤로 미룬다
     */
    fun deviceControlTier(item: ChainItem): Int {
        if (isWeakSmallDeviceModel(item.providerId, item.modelId)) return 3
        if (isGeminiFlashFast(item)) return 0
        if (item.vision) return 1
        return 2
    }

    fun orderDevice(
        items: List<ChainItem>,
        ewmaMs: Map<String, Long> = emptyMap(),
        slowUntil: Map<String, Long> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        visionFirst: Boolean = false,
    ): List<ChainItem> {
        if (items.size <= 1) return items
        fun weak(item: ChainItem): Int = if (isWeakSmallDeviceModel(item.providerId, item.modelId)) 1 else 0
        fun visionTier(item: ChainItem): Int = if (visionFirst && !item.vision) 1 else 0
        fun recentSlow(item: ChainItem): Int = if ((slowUntil[item.key] ?: 0L) > nowMs) 1 else 0
        return items.map { it to deviceScore(it, ewmaMs[it.key], slowUntil[it.key] ?: 0L, nowMs) }
            .sortedWith(
                compareBy<Pair<ChainItem, Int>> { weak(it.first) }
                    .thenBy { visionTier(it.first) }
                    .thenBy { deviceControlTier(it.first) }
                    .thenBy { recentSlow(it.first) }
                    .thenByDescending { it.second }
                    .thenBy { ewmaMs[it.first.key] ?: Long.MAX_VALUE }
            ).map { it.first }
    }

    /**
     * 1.0.123 — 화면 조작 속도 ↔ 정확도 슬라이더(balance)에 따른 후보 정렬.
     *  - balance ≥ [com.nexus.agent.agent.UiControlPolicy.SMART_MODEL_FROM] (0.6): 상위 정확 모델 비중 확대
     *    — premiumTier(Pro → Claude → GPT → Flash → 기타) 순, 같은 등급 안에서는 화면 조작 빠른 순서(deviceControlTier)
     *  - 그 외(균형 · 속도 우선): 실측 지연 반영 초고속 순서([orderDevice])
     */
    fun orderDeviceByBalance(
        items: List<ChainItem>,
        balance: Float,
        ewmaMs: Map<String, Long> = emptyMap(),
        slowUntil: Map<String, Long> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
        visionFirst: Boolean = false,
    ): List<ChainItem> {
        if (items.size <= 1) return items
        if (com.nexus.agent.agent.UiControlPolicy.preferSmartModel(balance)) {
            return items.sortedWith(
                compareBy<ChainItem> { premiumTier(it) }
                    .thenBy { deviceControlTier(it) }
                    .thenBy { ewmaMs[it.key] ?: Long.MAX_VALUE }
            )
        }
        return orderDevice(items, ewmaMs, slowUntil, nowMs, visionFirst)
    }

    /** 화면 조작용 실측 보정 속도 점수: 정적 speedScore + 실측 지연 보정 - 최근 느렸던 모델 감점 - 소형 모델 감점 */
    fun deviceScore(item: ChainItem, ewma: Long? = null, slowUntil: Long = 0L, nowMs: Long = System.currentTimeMillis()): Int {
        var s = speedScore(item.providerId, item.modelId)
        if (ewma != null && ewma > 0L) {
            s += when {
                ewma <= 600L -> 30
                ewma <= 1_200L -> 15
                ewma <= 2_000L -> 0
                ewma <= 3_500L -> -30
                else -> -60
            }
        }
        if (slowUntil > nowMs) s -= 100
        // 1.0.85 — allam-2-7b 같은 소형·저능 모델은 화면 조작에서 사실상 제외한다
        if (isWeakSmallDeviceModel(item.providerId, item.modelId)) s -= 200
        return s
    }

    // ─────────── 1.0.86 — 최상위 모델 우선 직결 (저성능 소형 모델 후보 제외) ───────────

    /**
     * 1.0.86 — 코딩·GitHub 수정·멀티 스텝 웹 자동화·화면 조작에서 아예 후보에서 빼야 하는 소형·저능 모델인가.
     *  allam-2-7b · 1~9B · 12B · tiny/lfm/smollm/phi-3-mini · groq/cerebras 의 70B 미만 소형 모델.
     *  단, Gemini Flash/Flash-Lite 는 작은 파라미터라도 추론·비전 성능이 좋아 제외하지 않는다.
     */
    fun isWeakSmallModel(providerId: String, modelId: String): Boolean {
        val m = modelId.trim().lowercase()
        val p = providerId.trim().lowercase()
        if (isWeakSmallDeviceModel(providerId, modelId)) return true
        if (p == "gemini" || m.contains("gemini")) return false
        // groq · cerebras 의 초고속 소형(70B 미만) 오픈 모델 — gpt-oss-120b · qwen 235b · llama-3.3-70b · kimi · glm 만 남긴다
        val bigOpen = m.contains("120b") || m.contains("235b") || m.contains("480b") || m.contains("70b") || m.contains("72b") ||
            m.contains("kimi") || m.contains("glm-") || m.contains("deepseek") || m.contains("qwen3-max") || m.contains("r1")
        if ((p == "groq" || p == "cerebras") && !bigOpen) return true
        if (Regex("(^|[/\\-_.:])(1b|2b|3b|4b|5b|6b|7b|8b|9b|12b|13b|14b|20b|24b|27b|32b|34b)([/\\-_.:]|$)").containsMatchIn(m) &&
            !m.contains("coder") && !m.contains("devstral") && !m.contains("qwen3") && !m.contains("qwq")
        ) return true
        return false
    }

    /**
     * 1.0.86 — 최상위 가용 모델 등급 (낮을수록 우선 · 순수 로직):
     *  0 = Gemini Pro (최상위 추론)
     *  1 = Claude (Opus · Sonnet)
     *  2 = GPT (OpenAI · ChatGPT 상위)
     *  3 = Gemini Flash (빠른 비전 고지능)
     *  4 = Groq/Cerebras 70B+ · DeepSeek · Qwen 대형 · GLM · Kimi · 기타 코딩 특화
     *  5 = 기타 일반 모델
     *  9 = 저성능 소형 모델 (allam-2-7b 등 — 후보에서 제외)
     */
    fun premiumTier(item: ChainItem): Int {
        if (isWeakSmallModel(item.providerId, item.modelId)) return 9
        val p = item.providerId.trim().lowercase()
        val m = item.modelId.trim().lowercase()
        val gemini = p == "gemini" || m.contains("gemini")
        if (gemini && hasPart(m, "pro")) return 0
        if (isClaude(item)) return 1
        if (isGpt(item)) return 2
        if (gemini) return 3
        if (m.contains("70b") || m.contains("72b") || m.contains("120b") || m.contains("235b") || m.contains("480b") ||
            m.contains("deepseek") || m.contains("qwen") || m.contains("glm-") || m.contains("kimi") || m.contains("coder") || m.contains("devstral")
        ) return 4
        return 5
    }

    /** 1.0.86 — 저성능 소형 모델을 후보에서 제외한다 (전부 소형이면 원래 목록 유지 — 빈 후보 방지) */
    fun dropWeakSmall(items: List<ChainItem>): List<ChainItem> {
        val strong = items.filter { !isWeakSmallModel(it.providerId, it.modelId) }
        return strong.ifEmpty { items }
    }

    /**
     * 1.0.86 — 코딩·GitHub 수정·멀티 스텝 웹 자동화·화면 조작용 최상위 모델 우선 정렬.
     *  소형 모델(allam-2-7b · 1~9B)은 아예 빠지고, Gemini Pro → Claude → GPT → Gemini Flash → Groq 70B+ 순으로 직결한다.
     */
    fun orderPremium(items: List<ChainItem>): List<ChainItem> =
        dropWeakSmall(items).sortedWith(compareBy<ChainItem> { premiumTier(it) })

    /** 1.0.86 — 이 요청이 최상위 모델을 직결해야 하는 작업(코딩·GitHub·웹 자동화)인가 */
    fun needsPremiumModel(goal: String): Boolean {
        val t = goal.lowercase()
        if (com.nexus.agent.github.GitHubPolicy.isGitHubWork(goal)) return true
        val web = listOf("웹사이트", "사이트", "홈페이지", "웹에서", "웹으로", "브라우저", "로그인해서", "폼", "양식", "예약 페이지", "주문", "결제")
        if (web.any { t.contains(it) } && (codingWords.any { t.contains(it) } || listOf("해 줘", "해줘", "해 놔", "해놔", "수정", "입력", "작성", "올려", "찾아", "확인").any { t.contains(it) })) return true
        return codingWords.any { t.contains(it) }
    }

    /** API 도메인(업무/학습/글쓰기/코딩)을 기존 TaskDomain 으로 옮긴다 */
    fun domainFor(intent: IntentKind): TaskDomain = when (intent) {
        IntentKind.SMALL_TALK -> TaskDomain.FAST
        IntentKind.WORK -> TaskDomain.LEARNING
        IntentKind.CODING -> TaskDomain.CODING
        IntentKind.WRITING -> TaskDomain.WRITING
        IntentKind.DEVICE -> TaskDomain.FAST
        IntentKind.PLAN -> TaskDomain.GENERAL
        IntentKind.UNKNOWN -> TaskDomain.GENERAL
    }

    /** 상태 줄에 표시할 분류 안내 */
    fun describe(intent: IntentKind, model: ChainItem): String = when (intent) {
        IntentKind.SMALL_TALK -> "빠른 AI(${ModelSkills.shortName(model.modelId)}) 즉답"
        IntentKind.WORK -> "업무·검색 AI(${ModelSkills.shortName(model.modelId)}) 선택"
        IntentKind.CODING -> "코딩 전문 AI(${ModelSkills.shortName(model.modelId)}) 선택"
        IntentKind.WRITING -> "글쓰기 AI(${ModelSkills.shortName(model.modelId)}) 선택"
        IntentKind.DEVICE -> "화면 조작 AI(${ModelSkills.shortName(model.modelId)}) 선택"
        IntentKind.PLAN -> "상위 추론 AI(${ModelSkills.shortName(model.modelId)}) 선택"
        IntentKind.UNKNOWN -> ModelSkills.selectionReason(TaskDomain.GENERAL, model)
    }
}
