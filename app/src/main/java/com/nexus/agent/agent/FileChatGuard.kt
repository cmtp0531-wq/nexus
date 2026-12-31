package com.nexus.agent.agent

import com.nexus.agent.ai.FileOrganizeIntent

/**
 * 1.0.98 — 파일 정리 요청이 대화 경로(runChat)로 새었을 때 도구 없이
 * "스캔부터 할 테니까 잠시만 기다려" 같은 빈 약속만 남기지 않도록 막는 순수 가드 (Android 의존 없음 · 단위 테스트 대상).
 *
 *  대화 경로는 파일 도구(list_files·mkdir·move_file·rename_file)를 실행하지 않으므로, 거기서 "정리해 줄게 / 기다려 / 스캔부터 할게"라고
 *  답하는 것은 실행하지 않은 일을 한 것처럼 말하는 것이다. 이 가드에 걸리면 그 약속 문구를 지우고 정직한 안내로 바꾼다.
 */
object FileChatGuard {

    const val CHAT_PATH_MESSAGE =
        "대화 경로에서는 파일을 실제로 옮기거나 이름을 바꿀 수 없어. 방금 요청을 한 번 더 보내 주면 파일 도구로 목록부터 확인해서 처리해."

    /** 예고·지연·약속만 하는 표현 */
    private val promiseRe = Regex(
        "(?:할\\s*게|할게|해\\s*줄게|해줄게|해\\s*드릴게|해드릴게|기다려|잠시만|조금만|이따가?|곧\\s*(?:할|해|낼)|시작할게|진행할게|스캔부터|스캔할게|" +
            "불러와서|불러올게|바꿔줄게|바꿔\\s*줄게|바꿀게|옮겨줄게|옮겨\\s*줄게|옮길게|만들어줄게|만들게|분류해\\s*줄게|정리해\\s*줄게|정리할게|할\\s*테니까|테니까|" +
            "수정해줄게|분류하고|정리하고|정리 시작|스캔|분류해서|묶어서|묶고)"
    )

    /** 실제로 파일을 옮겼다·바꿨다고 보고하는 형태 (진짜 결과가 있는 답) */
    private val doneRe = Regex("(?:정리했어|정리했습니다|옮겼어|옮겼습니다|바꿨어|바꿨습니다|만들었어|생성했어|완료했어|\\d+\\s*(?:개|건|개를|개의)\\s*(?:파일)?\\s*(?:를|을)?\\s*(?:옮|이동|정리|변경|바꿨|바꿈))")

    /**
     * 파일 정리 요청인데 답이 실제 결과 없이 '해 주겠다 · 기다려 · 스캔 · 분류' 같은 약속·예고만 늘어놓는가.
     * 대화 경로는 도구를 쓰지 않으므로 약속은 거짓이 된다.
     */
    fun isFileWorkEmptyPromise(goal: String, reply: String): Boolean {
        if (!FileOrganizeIntent.isRequest(goal)) return false
        val r = reply.trim()
        if (r.isEmpty()) return false
        if (doneRe.containsMatchIn(r)) return false
        return promiseRe.containsMatchIn(r) || r.length <= 160
    }
}
