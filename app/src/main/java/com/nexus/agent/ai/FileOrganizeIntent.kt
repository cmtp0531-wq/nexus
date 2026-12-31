package com.nexus.agent.ai

/**
 * 1.0.98 — "핸드폰·내부 저장소·다운로드·폴더·파일을 정리·분류·묶기·이동·이름 변경·폴더 생성·스캔해 달라"는
 * 요청을 정확히 알아보는 순수 로직 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  사용자 제보(2026-12-31 08:23 스크린샷): `"핸드폰의 파일들 카테고리별로 묶고 이름도 파일 내용따라 바꿔서 예쁘게 정리해줘"` 가
 *  `AiRoute.CHAT`(대화 경로)으로 오판돼 도구 없는 FAST 모델이 `"먼저 저장소 스캔부터 할 테니까 잠시만 기다려"` 같은
 *  빈 약속만 반복했다.
 *
 *  - 저장소 낱말(핸드폰·내부 저장소·다운로드·폴더·파일…) + 정리 동작 낱말(정리·분류·묶·이동·옮기·이름 변경·리네임·폴더 생성·스캔…)이
 *    함께 있으면 true → 절대 대화(runChat)로 보내지 않고 파일 도구(list_files·mkdir·move_file·rename_file)를 실행하는
 *    기기 도구 루프로 직결한다.
 *  - "파일 정리 방법 알려줘" · "폴더 정리 앱 추천해줘" 같은 방법·추천 질문은 false (대화로 답해도 된다).
 *  - "코드 정리해줘" · "보고서 정리해줘" 처럼 코드·글 정리는 파일 정리 도구 대상이 아니다.
 */
object FileOrganizeIntent {

    /** 기기 안 파일·저장소를 가리키는 말 */
    val storageWords: List<String> = listOf(
        "핸드폰", "휴대폰", "스마트폰", "내부 저장소", "내부저장소", "저장소", "다운로드", "download", "downloads",
        "폴더", "디렉토리", "디렉터리", "directory", "folder", "파일", "file",
    )

    /** 파일을 실제로 정리·이동·변경하는 동작 낱말 */
    val organizeWords: List<String> = listOf(
        "정리", "분류", "묶", "이동", "옮기", "옮겨", "옮길", "이름 변경", "이름변경", "이름 바꾸", "이름바꾸", "이름 바꿔", "이름바꿔",
        "이름 바꿀", "이름바꿀", "리네임", "rename", "폴더 생성", "폴더생성", "폴더 만들", "폴더만들", "폴더를 만들", "폴더를만들",
        "디렉토리 생성", "디렉터리 생성", "스캔", "scan", "정돈", "카테고리", "sort", "organize", "tidy",
    )

    /** 방법·추천·설명을 묻는 말 — 도구 실행 대상이 아니라 대화로 답해도 된다 */
    private val questionWords: List<String> = listOf(
        "알려", "가르쳐", "추천", "뭐가 좋", "뭐가 나", "뭐가 편", "뭐가 쉬", "어떻게", "방법", "가이드", "꿀팁", "팁 ", "how to",
    )
    private val howToRe = Regex("(?:정리하는|분류하는|옮기는|바꾸는|만드는|생성하는)\\s*(?:법|방법|순서|과정)")

    /** 코드·글 정리 문맥 — 파일 정리 도구와 무관하다 */
    private val codeOrWritingWords: List<String> = listOf(
        "코드", "소스", "리팩터", "리팩토링", "함수", "클래스", "문장", "에세이", "보고서", "독후감", "요약",
    )

    /**
     * 1.0.101 — 파일 정리 직후의 후속 재분류·이동 명령 동사.
     *  "~이면 넣어" · "~는 다 ~에 넣어" · "~폴더로 옮겨" · "~로 묶어" · "~빼" · "~따로 둬" · "무조건 넣어" ·
     *  "코딩이면 무조건 넣어" · "개발 파일은 다 넣어" · "~유지해" · "~분류해"
     */
    val followUpMoveWords: List<String> = listOf(
        "넣어", "넣어줘", "넣어 줘", "넣어라", "넣자", "넣기", "넣고", "집어넣", "집어 넣",
        "옮겨", "옮겨줘", "옮겨 줘", "옮기", "옮길", "옮겨라", "이동해", "이동해줘", "이동시켜", "이동시켜줘",
        "묶어", "묶어줘", "묶어 줘", "묶자", "묶기",
        "빼", "빼줘", "빼 줘", "빼라", "빼자", "빼고",
        "따로 둬", "따로둬", "따로 놔", "따로놔", "따로 빼", "따로빼", "분리해", "분리",
        "분류해", "분류해줘", "분류해 줘", "분류",
        "유지해", "유지해줘", "유지",
    )

    /** 명시적으로 새 코드를 만들어 달라는 말 — 파일 작업 뒤라도 이건 파일 이동이 아니라 코딩이다 */
    private val codeBuildWords: List<String> = listOf(
        "짜줘", "짜 줘", "짜라", "만들어줘", "만들어 줘", "만들어라", "만들자", "작성해", "작성해줘", "구현해", "구현해줘",
        "코딩해", "코딩해줘", "고쳐줘", "고쳐 줘", "고쳐라", "수정해줘", "리팩터", "리팩토링", "디버그", "버그 고쳐", "코드 작성",
    )

    /** 파일 정리·이동·분류 맥락이 남은 메시지인가 (사용자 요청 또는 AI 정리 완료 보고) */
    fun hasFileWorkContext(text: String): Boolean {
        val low = text.trim().lowercase()
        if (low.isEmpty()) return false
        if (isRequest(text)) return true
        if (!storageWords.any { low.contains(it) }) return false
        if (organizeWords.any { low.contains(it) } || followUpMoveWords.any { low.contains(it) }) return true
        return listOf("이동 완료", "분류 완료", "이동했", "분류했", "옮겼", "넣었", "유지", "정돈").any { low.contains(it) }
    }

    /**
     * 1.0.101 — 파일 정리를 막 끝낸 직후의 후속 재분류·이동 명령인가.
     *  - 최근 파일 작업 맥락([hasRecentFileWork])이 있어야만 true.
     *  - "코딩이면 무조건 넣어" · "개발한 거잖아 넣어" · "개발 파일은 다 넣어" 처럼 "코딩"·"개발"·"앱"·"코드"·"게임" 이
     *    들어 있어도, 내려진 동작이 넣기·옮기기·묶기·빼기·분류·유지이면 코드 작성(CODING)·대화(CHAT)가 아니라 파일 이동(DEVICE)이다.
     *  - 질문(`?`) · 방법 질문 · 명시적 코드 생성 요청("짜줘"·"만들어줘"·"구현해" …)은 false.
     */
    fun isFollowUpMove(text: String, hasRecentFileWork: Boolean): Boolean {
        if (!hasRecentFileWork) return false
        val raw = text.trim()
        if (raw.isEmpty()) return false
        val low = raw.lowercase()
        if (low.endsWith("?") || low.endsWith("？")) return false
        if (howToRe.containsMatchIn(low)) return false
        if (codeBuildWords.any { low.contains(it) }) return false
        return followUpMoveWords.any { low.contains(it) }
    }

    /**
     * 기기 안 파일을 정리·분류·묶기·이동·이름 변경·폴더 생성·스캔해 달라는 요청인가.
     *  - 저장소 낱말 + 정리 동작 낱말이 둘 다 있어야 한다.
     *  - 방법·추천 질문(?, 알려, 추천, 방법 …)은 false.
     *  - "파일" 낱말 없이 코드·글 정리 문맥이면 false.
     */
    fun isRequest(goal: String): Boolean {
        val raw = goal.trim()
        if (raw.isEmpty()) return false
        val low = raw.lowercase()
        if (low.endsWith("?") || low.endsWith("？")) return false
        if (questionWords.any { low.contains(it) } || howToRe.containsMatchIn(low)) return false
        if (!storageWords.any { low.contains(it) }) return false
        val organize = organizeWords.any { low.contains(it) }
        if (!organize) return false
        // "코드 정리해줘" · "보고서 정리해줘" 는 파일 정리가 아니다 ("파일" 낱말이 있으면 파일 정리로 본다)
        val codeContext = codeOrWritingWords.any { low.contains(it) } && !low.contains("파일") && !low.contains("폴더")
        if (codeContext) return false
        return true
    }
}
