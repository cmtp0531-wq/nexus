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
