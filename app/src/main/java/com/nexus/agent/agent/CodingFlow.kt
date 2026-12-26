package com.nexus.agent.agent

import org.json.JSONObject

/** 코딩 단계 진행 상태 (1.0.22 — 클로드식 단계별 추론) */
enum class CodingStageState { PENDING, RUNNING, DONE, FAILED }

/** 코딩 작업 카드에 보여 주는 단계 한 줄 */
data class CodingStep(
    val n: Int,
    val title: String,
    val thought: String = "",
    val state: CodingStageState = CodingStageState.PENDING,
)

/** 계획 단계에서 모델이 정리한 요구사항 분석 · 구조/UI 설계 */
data class CodingPlan(val analysis: String, val design: String)

/** 모델 응답에서 꺼낸 코드 조각 */
data class CodePiece(val lang: String, val code: String, val intro: String)

/**
 * 1.0.22 — 채팅 안 코딩 능력의 순수 로직.
 *  - 자연어 코딩 요청 감지
 *  - 4단계 진행 상태 계산 (요구사항 분석 → 구조·UI 설계 → 코드 작성 → 아티팩트 생성)
 *  - 계획 JSON/텍스트 해석, 코드 펜스 추출, 답변 조립
 */
object CodingFlow {

    val TITLES = listOf("요구사항 분석", "구조·UI 설계", "코드 작성", "아티팩트 생성")

    /**
     * 1.0.36 — 클로드 코드 작업 로그식 프로덕션 코딩 파이프라인 단계.
     * 설계 → 코드 작성 → 정적 검사 → QA 비판적 검수 & 수정 → 아티팩트 갱신
     */
    val PRODUCTION_TITLES = listOf("아키텍처 설계", "코드 작성", "정적 검사", "QA 비판적 검수 & 수정", "아티팩트 갱신")

    /** 처음 상태: 1단계(요구사항 분석)가 실행 중, 나머지는 대기 */
    fun initialSteps(): List<CodingStep> = TITLES.mapIndexed { i, title ->
        CodingStep(i + 1, title, "", if (i == 0) CodingStageState.RUNNING else CodingStageState.PENDING)
    }

    /** 1.0.36 — 프로덕션 파이프라인 5단계 초기 상태 */
    fun productionSteps(): List<CodingStep> = PRODUCTION_TITLES.mapIndexed { i, title ->
        CodingStep(i + 1, title, "", if (i == 0) CodingStageState.RUNNING else CodingStageState.PENDING)
    }

    /** QA 비판적 검수 결과 */
    data class CriticQA(val pass: Boolean, val defects: List<String>, val raw: String = "")

    /**
     * 1.0.36 — QA 응답에서 판정(PASS/FAIL)과 결함 번호 목록을 꺼낸다.
     * 1.0.47 — 엄격화: `판정: PASS` 처럼 첫 줄에 **명시적 PASS 판정**이 있고,
     *          결함 번호 목록·결함 표현이 전혀 없을 때만 통과한다.
     *          판정이 없는 모호한 응답·파싱 실패는 절대 PASS 로 치지 않고 FAIL(파싱 실패)로 본다.
     */
    fun parseCriticQA(raw: String): CriticQA {
        val text = raw.trim()
        if (text.isEmpty()) return CriticQA(false, listOf("QA 응답이 비어 있음"), raw)
        val head = text.lines().take(3).joinToString(" ").uppercase()
        val verdictPass = Regex("(?:판정|VERDICT)\\s*[:：]?\\s*PASS\\b").containsMatchIn(head)
        val verdictFail = Regex("(?:판정|VERDICT)\\s*[:：]?\\s*FAIL\\b").containsMatchIn(head)
        val anyFail = Regex("\\bFAIL\\b").containsMatchIn(head)
        val numbered = Regex("""^\s*\d+[.)\]]\s*(.+)$""", RegexOption.MULTILINE).findAll(text)
            .map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
        val defectWords = listOf("결함", "문제점", "버그", "오류가 있", "미흡", "누락", "실패")
        // 1.0.52 — "결함 없음"·"버그를 찾지 못했다" 처럼 **없다**고 한 줄은 결함으로 세지 않는다
        val mentionsDefect = text.lines().any { line ->
            defectWords.any { line.contains(it) } && !Regex("없|않|못했|못 했|해결|고쳐졌").containsMatchIn(line)
        }
        val explicitPass = verdictPass && !verdictFail && !anyFail && numbered.isEmpty() && !mentionsDefect
        if (explicitPass) return CriticQA(true, emptyList(), raw)
        val parsed = when {
            numbered.isNotEmpty() -> numbered
            verdictPass && !verdictFail -> listOf("QA가 PASS 라고 했지만 결함 표현/번호 목록이 섞여 있어 통과 보류")
            verdictFail || anyFail -> text.lines().map { it.trim() }
                .filter { it.isNotEmpty() && !Regex("^(판정|verdict)\\s*[:：]?\\s*FAIL", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                .ifEmpty { listOf("QA가 FAIL 판정을 냈지만 결함 목록이 비어 있음") }
            else -> listOf("QA 판정을 해석할 수 없음(모호한 응답은 PASS 로 치지 않는다)")
        }
        return CriticQA(false, parsed.take(12), raw)
    }

    /** 채팅 기록에서 가장 최근에 만든 코드(아티팩트)를 찾는다 — 이어서 수정 요청 시 기존 코드를 컨텍스트로 넘긴다 */
    fun lastCodeFromMessages(messages: List<ChatItem>): CodePiece? {
        for (i in messages.indices.reversed()) {
            val m = messages[i]
            if (m.role != Role.NEXUS) continue
            if (!fenceRe.containsMatchIn(m.text)) continue
            val piece = extractCode(m.text)
            if (piece.code.isBlank()) continue
            return piece
        }
        return null
    }

    private val fenceRe = Regex("```([A-Za-z0-9_+.#-]*)[ \\t]*\\r?\\n([\\s\\S]*?)```")

    /** 완전히 새 결과물 하나를 가리키는 말 */
    private val wholeThings = listOf(
        "게임", "계산기", "사이트", "페이지", "웹앱", "앱", "어플", "프로그램", "툴", "도구", "시계", "퀴즈", "포트폴리오",
        "클론", "투두", "메모장", "캘린더", "가계부", "시뮬레이", "테트리스", "마인크래프트", "스네이크", "코드",
    )
    private val refersBack = listOf(
        "이거", "이것", "이 게임", "이 앱", "이 코드", "여기", "그거", "그 게임", "그 앱", "방금", "아까", "기존", "지금 거", "위에", "거기", "아티팩트",
    )

    /**
     * 1.0.52 — 직전 결과물을 고치라는 말인가, 새로 만들라는 말인가.
     * 예전에는 같은 방에 코드가 하나라도 있으면 "계산기 만들어줘" 도 앞의 게임 코드를 고치려 들었다.
     */
    fun wantsEdit(goal: String, prevCode: String): Boolean {
        if (prevCode.isBlank()) return false
        val t = goal.lowercase().trim()
        if (t.startsWith("아티팩트 수정") || t.contains("아티팩트 실행 중")) return true
        if (listOf("처음부터", "새로운", "새로 만들", "다른 게임", "다른 앱", "완전히 새").any { t.contains(it) }) return false
        if (refersBack.any { t.contains(it) }) return true
        val builds = buildVerbs.any { t.contains(it) } || t.contains("만들")
        if (builds && wholeThings.any { t.contains(it) } && !Regex("추가|넣어|바꿔|수정|고쳐|빼").containsMatchIn(t)) return false
        return true
    }

    /** "배경색 바꿔줘", "점수판 추가해" 같은 아티팩트 수정 지시인지 (코딩 모드에서 기존 아티팩트 수정 판단용) */
    fun looksLikeArtifactEdit(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        val words = listOf(
            "바꿔", "바꾸", "변경", "수정", "고쳐", "개선", "추가", "넣어", "넣고", "빼줘", "빼고", "지워", "없애",
            "키워", "줄여", "늘려", "크게", "작게", "색", "배경", "다크", "라이트", "테마", "버튼", "폰트", "글씨",
            "점수판", "속도", "이동", "애니메이션", "소리", "효과음", "최적화", "다듬어", "예쁘게", "모바일",
        )
        return words.any { t.contains(it) }
    }

    /** 1.0.80 — 코드 산출물을 가리키는 명사 (명사만으로는 절대 코딩 요청이 아니다) */
    private val strongWords = listOf(
        "html", "css", "javascript", "자바스크립트", "타입스크립트", "typescript", "웹앱", "웹 앱",
        "웹페이지", "웹 페이지", "웹사이트", "웹 사이트", "스크립트", "코드", "프로그램",
    )

    /** 1.0.80 — 실제로 무언가를 제작해 달라는 동사 (이 동사가 있어야만 코딩 요청) */
    private val buildVerbs = listOf(
        "만들어줘", "만들어 줘", "만들어봐", "만들어 봐", "만들어", "만들", "짜줘", "짜 줘", "짜봐", "짜 ",
        "구현해", "구현해줘", "구현해 줘", "구현", "작성해줘", "작성해 줘", "작성해", "코딩", "개발해", "개발",
        "빌드해", "빌드", "프로그램으로", "코드로 짜", "코드를 짜", "코드 짜", "코드 작성",
    )

    /** 1.0.80 — 이미 있는 코드·앱을 고쳐 달라는 수정 동사 */
    private val editVerbs = listOf(
        "고쳐줘", "고쳐 줘", "고쳐", "고치", "수정해", "수정해줘", "수정", "리팩터", "디버그", "디버깅",
        "버그 고", "에러 고", "오류 고", "최적화해",
    )

    /** 소프트웨어 산출물 명사 */
    private val softwareNouns = listOf(
        "게임", "계산기", "사이트", "페이지", "앱", "어플", "프로그램", "툴", "도구", "위젯", "애니메이션",
        "시계", "타이머", "스네이크", "퀴즈", "랜딩", "포트폴리오", "클론", "투두", "할 일", "메모장",
        "캘린더", "차트", "그래프", "버튼", "화면", "배경", "효과", "함수", "코드", "미니",
    )

    /**
     * 1.0.80 — 항의·질문·부정·기기/원격 제어 문맥 (어떤 명사가 섞여 있어도 코딩 요청이 아니다).
     *  사용자 제보: "아니 핸드폰 잠금해제하라고 했잖아 왜 웹페이지 여는데" 가 "웹페이지" 때문에 코딩으로 빠졌다.
     *  → 특정 문장 예외가 아니라 분류 구조 자체를 바꿨다: 명사만으로는 코딩이 되지 않고, 제작/수정 동사가 분명해야 하며,
     *    항의·부정·질문·기기 조작 문맥은 무조건 코딩에서 제외한다.
     */
    private val complaintWords = listOf(
        "했잖아", "하라고", "하지 마", "하지마", "하지 말", "열지 마", "열지마", "그만", "안 돼", "안돼",
        "틀렸", "이상해", "말고", "어떻게 생각", "잠금해제", "잠금 해제", "unlock",
    )
    private val questionWords = listOf("왜", "뭐야", "뭐지", "어때", "뭐임", "뭔데")

    /** 기기·원격 제어 문맥 (제작 동사가 없으면 코딩이 아니다) */
    private val deviceContextWords = listOf("휴대폰", "핸드폰", "스마트폰", "태블릿", "잠금", "화면", "원격", "설정", "와이파이", "블루투스")

    /** 코딩 요청으로 보면 안 되는 항의·부정·질문·기기 조작 문맥인가 */
    fun isNonCodingContext(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        val strongFix = buildVerbs.any { t.contains(it) } || editVerbs.any { t.contains(it) }
        if (complaintWords.any { t.contains(it) }) return true
        if (t.startsWith("아니")) return true
        // "왜 ~ 여는데" · "이 앱 왜 이렇게 느려" 같은 항의·질문은 제작/수정 동사가 없으면 코딩이 아니다
        if (!strongFix && questionWords.any { t.contains(it) }) return true
        if (LockUnlockCommand.isUnlockCommand(t)) return true
        // "사이트 열지 마" · "웹페이지 열어줘" 처럼 여는 것만 요청하는 경우 (제작 동사 없음)
        val openOnly = listOf("열어", "열지", "켜줘", "켜 줘", "틀어", "실행해", "들어가", "접속").any { t.contains(it) } &&
            buildVerbs.none { t.contains(it) } && editVerbs.none { t.contains(it) }
        if (openOnly) return true
        if (t.endsWith("?") || t.endsWith("어때") || t.contains("느려") || t.contains("안 열") || t.contains("안열")) return true
        return false
    }

    /**
     * 1.0.80 — 자연어가 코딩 요청인가 (제작/수정 동사 중심으로 재설계).
     *  - "웹페이지"·"앱"·"사이트"·"게임" 같은 명사만 있어서는 절대 코딩이 아니다.
     *  - 실제로 코드를 작성·수정해 달라는 제작/수정 동사가 있고, 그 대상이 소프트웨어 산출물일 때만 true.
     *  - 항의("왜 ~ 여는데", "~하라고 했잖아"), 부정("~하지 마", "아니 ~"), 질문, 기기·원격 조작 문맥은 어떤 명사가 있어도 false.
     */
    fun isCodingRequest(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        if (isNonCodingContext(t)) return false
        val build = buildVerbs.any { t.contains(it) }
        val edit = editVerbs.any { t.contains(it) }
        if (!build && !edit) return false
        val artifact = strongWords.any { t.contains(it) } || softwareNouns.any { t.contains(it) } ||
            t.contains("```") || Regex("(?i)<(html|!doctype|div|canvas|script)\\b").containsMatchIn(t)
        if (!artifact) return false
        // 기기·원격 제어 문맥은 제작 동사가 있어도 코딩이 아니다
        if (deviceContextWords.any { t.contains(it) } && !strongWords.any { t.contains(it) }) return false
        return true
    }

    /**
     * 1.0.75 — 3D 게임·물리 시뮬레이션·복잡한 인터랙티브 웹 요청인지.
     * "옷 시뮬레이션 만들어줘" 처럼 일반 softwareNouns 목록에 없는 고난도 웹 코딩도
     * 단순 채팅이 아니라 코딩 파이프라인(실행·검증 루프)으로 보내기 위한 판별.
     */
    fun isHeavyWebCoding(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        if (isNonCodingContext(t)) return false
        val topic = listOf(
            "html", "웹", "게임", "3d", "3디", "시뮬레이션", "시뮬레이터", "물리", "마인크래프트", "오픈월드",
            "옷", "천", "cloth", "physics", "애니메이션", "webgl", "canvas", "캔버스", "렌더", "캐릭터", "지형",
        ).any { t.contains(it) }
        if (!topic) return false
        // 추천·설명·질문만 하는 경우(만들기 동사 없음)는 코딩으로 보내지 않는다
        val build = buildVerbs.any { t.contains(it) } || listOf("만들", "짜", "구현", "코딩", "코드", "프로그램", "개발", "고쳐", "수정").any { t.contains(it) }
        return build
    }

    /** 처음 상태: 1단계(요구사항 분석)가 실행 중, 나머지는 대기 */
    // initialSteps() 는 위에서 1.0.36 productionSteps() 와 함께 정의한다.

    /**
     * [n] 단계를 [state] 로 바꾼다.
     * 앞 단계가 아직 남아 있으면 DONE 으로 마감하고, 실패 단계는 건드리지 않는다.
     */
    fun update(steps: List<CodingStep>, n: Int, state: CodingStageState, thought: String? = null): List<CodingStep> =
        steps.map { s ->
            when {
                s.n == n -> s.copy(state = state, thought = thought?.take(400) ?: s.thought)
                state != CodingStageState.PENDING && s.n < n && s.state != CodingStageState.FAILED -> s.copy(state = CodingStageState.DONE)
                else -> s
            }
        }

    /** 도중에 멈추거나 실패하면 지금 실행 중인 단계를 FAILED 로 표시한다. */
    fun fail(steps: List<CodingStep>, thought: String? = null): List<CodingStep> =
        steps.map { s ->
            if (s.state == CodingStageState.RUNNING) s.copy(state = CodingStageState.FAILED, thought = thought?.take(400) ?: s.thought) else s
        }

    private fun stripFence(raw: String): String {
        val t = raw.trim()
        val m = Regex("```(?:json|JSON)?\\s*\\n([\\s\\S]*?)```").find(t)
        return (m?.groupValues?.get(1) ?: t).trim()
    }

    private fun balancedObject(s: String): String? {
        val start = s.indexOf('{'); if (start < 0) return null
        var depth = 0; var inStr = false; var esc = false
        for (i in start until s.length) {
            val ch = s[i]
            if (inStr) {
                if (esc) esc = false else if (ch == '\\') esc = true else if (ch == '"') inStr = false
            } else when (ch) {
                '"' -> inStr = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return s.substring(start, i + 1) }
            }
        }
        return null
    }

    private fun tag(text: String, vararg names: String): String {
        for (n in names) {
            val m = Regex("<\\s*${Regex.escape(n)}\\s*>([\\s\\S]*?)<\\s*/\\s*${Regex.escape(n)}\\s*>", RegexOption.IGNORE_CASE).find(text)
            if (m != null) return m.groupValues[1].trim()
        }
        return ""
    }

    /** 계획 응답을 요구사항 분석 · 설계로 나눈다. JSON, 태그, 일반 텍스트 모두 받는다. */
    fun parsePlan(raw: String): CodingPlan {
        val cleaned = stripFence(raw)
        val json = runCatching { JSONObject(balancedObject(cleaned) ?: cleaned) }.getOrNull()
        if (json != null) {
            fun first(vararg keys: String): String = keys.firstNotNullOfOrNull { k ->
                json.optString(k).takeIf { it.isNotBlank() && it != "null" }
            }.orEmpty().trim()
            val a = first("analysis", "requirements", "analyze", "요구사항", "분석")
            val d = first("design", "structure", "ui", "plan", "설계", "구조")
            if (a.isNotBlank() || d.isNotBlank()) {
                return CodingPlan(
                    a.take(400).ifBlank { "요청한 결과물의 목적과 필요한 기능을 정리했어요." },
                    d.take(400).ifBlank { "한 파일 안에 UI와 동작을 담는 간단한 구조로 설계했어요." },
                )
            }
        }
        val ta = tag(cleaned, "analysis", "requirements", "분석")
        val td = tag(cleaned, "design", "structure", "설계")
        if (ta.isNotBlank() || td.isNotBlank()) {
            return CodingPlan(
                ta.take(400).ifBlank { "요청한 결과물의 목적과 필요한 기능을 정리했어요." },
                td.take(400).ifBlank { "한 파일 안에 UI와 동작을 담는 간단한 구조로 설계했어요." },
            )
        }
        val lines = cleaned.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val a = lines.firstOrNull().orEmpty().take(400)
        val d = lines.drop(1).joinToString(" ").take(400)
        return CodingPlan(
            a.ifBlank { "요청한 결과물의 목적과 필요한 기능을 정리했어요." },
            d.ifBlank { "한 파일 안에 UI와 동작을 담는 간단한 구조로 설계했어요." },
        )
    }

    fun guessLang(code: String): String {
        val lower = code.trimStart().lowercase()
        return when {
            lower.startsWith("<!doctype html") || lower.startsWith("<html") || (lower.contains("<body") && lower.contains("<")) -> "html"
            lower.startsWith("<svg") -> "svg"
            lower.startsWith("function ") || lower.contains("document.") || lower.contains("const ") || lower.contains("=>") -> "js"
            lower.startsWith("body {") || lower.contains("{") && lower.contains(":") && lower.contains(";") -> "css"
            else -> "txt"
        }
    }

    /**
     * 모델 응답에서 코드 블록을 꺼낸다. 펜스가 없으면 통째로 코드로 본다.
     * 1.0.52 — 블록이 여럿이면 첫 번째가 아니라 **완성된 HTML 문서 → 가장 긴 블록** 순으로 고른다
     *          (앞에 설치 명령이나 예시 조각이 먼저 나오면 그걸 결과물로 저장하던 문제).
     *          HTML 과 따로 나온 css·js 블록은 문서 안에 합친다.
     */
    fun extractCode(raw: String): CodePiece {
        val t = raw.trim()
        val all = fenceRe.findAll(t).toList()
        val rest = all.lastOrNull()?.let { t.substring(it.range.last + 1) } ?: t
        // 마지막 블록이 닫히지 않은 채 끝났으면(잘림) 그쪽이 본문일 수 있다
        val tailOpen = Regex("```([A-Za-z0-9_+.#-]*)[ \\t]*\\r?\\n([\\s\\S]+)$").find(rest)
        fun isDoc(m: MatchResult) = m.groupValues[2].lowercase().let { it.contains("<!doctype html") || it.contains("<html") }
        val fence = (all.filter { isDoc(it) }.maxByOrNull { it.groupValues[2].length } ?: all.maxByOrNull { it.groupValues[2].length })
            ?.takeIf { f -> tailOpen == null || isDoc(f) || tailOpen.groupValues[2].length <= f.groupValues[2].length }
        if (fence != null) {
            val body = fence.groupValues[2].trim()
            val code = if (isDoc(fence)) mergeSideFiles(body, all.filter { it !== fence }) else body
            val intro = fenceRe.replace(t.substring(0, fence.range.first) + "\n" + t.substring(fence.range.last + 1), "").trim()
            return CodePiece(fence.groupValues[1].trim().lowercase().ifBlank { guessLang(code) }, code, intro)
        }
        val open = Regex("```([A-Za-z0-9_+.#-]*)[ \\t]*\\r?\\n([\\s\\S]+)$").find(t)
        if (open != null) {
            val code = open.groupValues[2].trim()
            return CodePiece(open.groupValues[1].trim().lowercase().ifBlank { guessLang(code) }, code, t.substring(0, open.range.first).trim())
        }
        return CodePiece(guessLang(t), t, "")
    }

    private fun mergeSideFiles(html: String, others: List<MatchResult>): String {
        fun of(vararg langs: String) = others.filter { it.groupValues[1].trim().lowercase() in langs }.joinToString("\n") { it.groupValues[2].trim() }
        // 문서가 바깥 파일(style.css · script.js)을 부르고 있을 때만 합친다 — 아니면 설명용 조각이다
        var out = html
        val cssLink = Regex("<link\\b[^>]*href\\s*=\\s*[\"'](?!https?:|//|data:)[^\"']+\\.css[\"'][^>]*>", RegexOption.IGNORE_CASE)
        val jsLink = Regex("<script\\b[^>]*src\\s*=\\s*[\"'](?!https?:|//|data:)[^\"']+\\.js[\"'][^>]*>\\s*</script>", RegexOption.IGNORE_CASE)
        val css = of("css"); val js = of("js", "javascript")
        if (css.isNotBlank()) cssLink.find(out)?.let { out = out.replaceRange(it.range, "<style>\n$css\n</style>") }
        if (js.isNotBlank()) jsLink.find(out)?.let { m ->
            out = out.removeRange(m.range)
            val end = out.lastIndexOf("</body>", ignoreCase = true)
            val tag = "<script>\n$js\n</script>\n"
            out = if (end >= 0) out.substring(0, end) + tag + out.substring(end) else out + "\n" + tag
        }
        return out
    }

    /** HTML `<title>`/`<h1>` 에서 아티팩트 이름 후보를 뽑는다. */
    fun htmlTitle(code: String): String {
        Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE).find(code)
            ?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        Regex("<h1[^>]*>([\\s\\S]*?)</h1>", RegexOption.IGNORE_CASE).find(code)
            ?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()?.takeIf { it.isNotBlank() }?.let { return it }
        return ""
    }

    /** 채팅 말풍선에 보여 줄 최종 답변(짧은 설명 + 코드 블록 하나). [qaSummary] 가 있으면 설명 앞에 QA 검수 요약을 붙인다. */
    fun assembleAnswer(intro: String, piece: CodePiece, qaSummary: String = ""): String {
        val cleanIntro = intro.trim().lines().filter { !it.trim().startsWith("```") && !it.trim().startsWith("QA 검수 통과") && !it.trim().startsWith("QA 검수") }.joinToString("\n").trim()
            .ifBlank { "완성했어요. 아래 아티팩트 카드에서 바로 미리보기하거나 편집할 수 있어요." }
        val lang = piece.lang.ifBlank { guessLang(piece.code) }
        val lead = if (qaSummary.isBlank()) cleanIntro else "$qaSummary\n$cleanIntro"
        return "$lead\n\n```$lang\n${piece.code}\n```"
    }
}
