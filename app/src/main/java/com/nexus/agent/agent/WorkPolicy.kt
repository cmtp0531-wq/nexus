package com.nexus.agent.agent

/**
 * 1.0.85 — 작업 실행 정책 (순수 Kotlin · 단위 테스트 대상).
 *
 *  "그럼 사용자한테 말하게 해. 웹사이트가 있는건 무조건 뒤에서 하고 사용자가 따로 요청하면 보여주면서 같이하고"
 *
 *  1) 웹사이트로 처리할 수 있는 작업(검색·조회·독스·노션·캔바·지메일 등)은 사용자가
 *     "보여 주면서 해" · "화면 띄워" · "같이 하" 라고 명시적으로 요청하기 전까지
 *     **무조건 BackgroundWebEngine(숨겨진 웹)으로 뒤에서 조용히 실행**한다.
 *  2) VITA·기기 설정·카메라·게임처럼 안드로이드 네이티브 앱 화면을 실제로 띄워야만 조작할 수 있는 작업은
 *     사용자가 이미 다른 앱을 보고 있거나 "지금 열어"·"독스 열어서 해" 같은 명시적 화면 전환 지시를 하지 않았으면
 *     화면을 갑자기 덮어쓰지 않고 먼저 한마디 확인한다:
 *       "이 작업은 앱 화면을 띄워야 조작할 수 있는데, 지금 열어서 진행할까?"
 *     승인하면 실행하고, 명시적으로 화면 전환을 지시한 경우("지금 열어")는 바로 실행한다.
 */
object WorkPolicy {

    /** 화면에 보여 주면서 같이 하라는 명시적 표현 */
    val SHOW_TOGETHER_WORDS = listOf(
        "보여 주면서", "보여주면서", "보여 주고", "보여주고", "같이 하", "같이하", "같이 해", "같이해",
        "함께 하", "함께해", "화면에 띄워", "화면 띄워", "화면에 띄우", "화면으로 보", "보면서 해", "보면서해",
        "지켜보", "내 화면", "같이 보", "같이보",
    )

    /** 지금 바로 앱 화면을 열어서 하라는 명시적 지시 */
    val OPEN_NOW_WORDS = listOf(
        "지금 열어", "지금열어", "바로 열어", "바로열어", "열어서 해", "열어서해", "띄워서 해", "띄워놓고",
        "독스 열어", "앱 열어", "지금 띄워", "지금 실행", "화면 보고", "보면서",
    )

    /** 네이티브 앱 화면 조작이 필요함을 뜻하는 말 */
    val NATIVE_SCREEN_HINTS = listOf(
        "설정", "카메라", "갤러리", "vita", "비타", "유튜브", "카톡", "인스타", "게임", "앱", "홈 화면",
        "키보드", "타임라인", "편집", "캡처", "사진", "동영상 편집",
    )

    /** 화면을 직접 눌러야 하는 동작 표현 */
    val SCREEN_VERBS = listOf(
        "눌러", "누르", "클릭", "탭", "스크롤", "켜줘", "켜 줘", "켜", "열어", "실행", "들어가", "입력", "타이핑",
        "작성", "보내", "검색창", "선택", "찍",
    )

    /** 화면 조작 없이 도구만으로 끝나는 작업 (알람·타이머·예약·날씨·파일 저장 등) */
    val TOOL_ONLY_WORDS = listOf(
        "알람", "타이머", "예약", "일정 등록", "날씨", "환율", "주가", "기억해", "remember",
        "pdf", "docx", "파일로", "번역", "요약해 줘", "계산해",
    )

    const val CONFIRM_SCREEN_SWITCH = "이 작업은 앱 화면을 띄워야 조작할 수 있는데, 지금 열어서 진행할까?"
    const val DECLINE_REPLY = "알겠어. 화면은 띄우지 않을게."

    val APPROVE_WORDS = listOf(
        "응", "ㅇㅇ", "ㅇ", "어", "열어", "진행", "해줘", "해 줘", "좋아", "그래", "오케이", "ok", "yes", "ㄱㄱ", "고고", "해",
    )
    val REJECT_WORDS = listOf("아니", "싫", "취소", "하지마", "하지 마", "꺼", "그만", "나중", "no", "stop")

    private fun compact(s: String): String = s.lowercase().replace(" ", "")

    /** 사용자가 웹을 화면에 보여 주면서 같이 하라고 요청했는가 */
    fun wantsVisibleWeb(goal: String): Boolean {
        val t = compact(goal)
        return SHOW_TOGETHER_WORDS.any { t.contains(compact(it)) }
    }

    /** 사용자가 지금 화면을 열어서 하라고 명시적으로 지시했는가 */
    fun explicitlyOpensNow(goal: String): Boolean {
        val t = compact(goal)
        return OPEN_NOW_WORDS.any { t.contains(compact(it)) }
    }

    /**
     * 웹사이트 작업(검색·조회·독스·노션·캔바·지메일 등)을 뒤에서 조용히 실행해야 하는가.
     *  - 사용자가 "보여 주면서 해"·"화면 띄워"·"같이 하"·"지금 열어" 라고 명시적으로 요청하기 전까지는 무조건 true.
     */
    fun shouldRunWebInBackground(goal: String, isWebOrSearchTask: Boolean): Boolean {
        if (!isWebOrSearchTask) return false
        if (wantsVisibleWeb(goal)) return false
        if (explicitlyOpensNow(goal)) return false
        if (BackgroundWebPolicy.needsNativeApp(goal)) return false
        return true
    }

    /**
     * 이 요청이 안드로이드 네이티브 앱 화면을 실제로 띄워야 조작할 수 있는 작업인가.
     *  - 화면 동작 표현(눌러·클릭·켜줘·열어…)이 있고, 알람·타이머 같은 도구 전용 작업이 아니면 true.
     */
    fun requiresNativeScreen(goal: String): Boolean {
        val t = compact(goal)
        if (t.isEmpty()) return false
        if (BackgroundWebPolicy.needsNativeApp(goal)) return true
        if (TOOL_ONLY_WORDS.any { t.contains(compact(it)) } && SCREEN_VERBS.none { t.contains(compact(it)) }) return false
        val hasVerb = SCREEN_VERBS.any { t.contains(compact(it)) }
        val hasHint = NATIVE_SCREEN_HINTS.any { t.contains(compact(it)) }
        return hasVerb && hasHint
    }

    /**
     * 네이티브 앱 화면을 띄워야 조작할 수 있는 작업인데, 화면을 갑자기 덮어쓰기 전에 사용자 확인이 필요한가.
     *  - 사용자가 "지금 열어"·"독스 열어서 해" 처럼 명시적으로 화면 전환을 지시했거나 "보여 주면서 해" 라고 했으면 확인 없이 바로 실행(false)
     *  - 그 외에는 확인(true) — 사용자가 다른 앱을 보고 있더라도 확인 후 승인 시 실행한다.
     */
    fun needsScreenSwitchConfirm(goal: String, nativeAppTask: Boolean, viewingOtherApp: Boolean = false): Boolean {
        if (!nativeAppTask) return false
        if (explicitlyOpensNow(goal) || wantsVisibleWeb(goal)) return false
        // 명시적 화면 전환 지시가 없으면 확인한다
        return true
    }

    /** 직전 확인 질문에 대한 승인인가 */
    fun isApproval(reply: String): Boolean {
        val t = compact(reply)
        if (t.isEmpty()) return false
        if (REJECT_WORDS.any { t == compact(it) || t.startsWith(compact(it)) || t.contains(compact(it)) }) return false
        return APPROVE_WORDS.any { t == compact(it) || t.startsWith(compact(it)) || t.contains(compact(it)) }
    }

    /** 직전 확인 질문에 대한 거절인가 */
    fun isRejection(reply: String): Boolean {
        val t = compact(reply)
        if (t.isEmpty()) return false
        return REJECT_WORDS.any { t == compact(it) || t.startsWith(compact(it)) || t.contains(compact(it)) }
    }
}
