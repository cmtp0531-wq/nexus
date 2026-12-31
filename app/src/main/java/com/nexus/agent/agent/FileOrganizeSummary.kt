package com.nexus.agent.agent

/**
 * 1.0.101 — 파일 정리 작업의 **실제 성공 횟수 집계 · 정직한 완료 보고 가드** (순수 Kotlin · Android 의존 없음 · 단위 테스트 대상).
 *
 *  사용자 제보 (2026-12-31 11:50): 파일 정리를 마친 뒤 AI 가 `"Apps 폴더: NEXUS-19.apk 등 앱 설치 파일 이동 완료"` ·
 *  `"Study_Videos 폴더: 공부 관련 영상 파일 분류 완료"` 라고 보고했지만 **"심지어 파일도 제대로 정리 안했다고"** 했다.
 *  즉 도구 호출 없이(또는 실패한 채로) "이동 완료"·"분류 완료"·"정리했어" 라고만 보고하는 거짓 완료 보고가 있었다.
 *
 *  - 한 번의 runDevice 작업의 스텝(도구 이름, 성공 여부)에서 mkdir · move_file · rename_file 성공/실패 횟수를 센다.
 *  - 파일 정리 작업인데 **실제로 옮기거나 이름을 바꾼 성공 횟수(move_file + rename_file)가 0건**인데도
 *    "이동 완료" · "분류 완료" · "정리했어" 같은 완료 문구를 쓰면, `"실제로 옮기거나 바꾼 파일은 0개입니다 (이유: …)"`
 *    안내를 덧붙여 거짓 완료 보고를 막는다.
 *  - 정상적으로 파일을 옮겼거나 이름을 바꿨으면(1건 이상) 원래 답을 그대로 둔다.
 */
object FileOrganizeSummary {

    /** 파일을 실제로 만드는 파일 정리 도구 이름 */
    val FILE_TOOLS: Set<String> = setOf("mkdir", "move_file", "rename_file")

    /** 집계 결과 — 성공/실패 횟수 */
    data class Counts(
        val mkdirOk: Int = 0,
        val moveOk: Int = 0,
        val renameOk: Int = 0,
        val mkdirFail: Int = 0,
        val moveFail: Int = 0,
        val renameFail: Int = 0,
    ) {
        /** 성공한 파일 도구 호출 합계 (mkdir + move_file + rename_file) */
        val totalOk: Int get() = mkdirOk + moveOk + renameOk
        /** 실제로 파일을 옮기거나 이름을 바꾼 성공 횟수 — 0이면 "정리했다"고 말할 수 없다 */
        val movedOrRenamed: Int get() = moveOk + renameOk
        val hasZeroMoves: Boolean get() = movedOrRenamed == 0
        val failed: Int get() = mkdirFail + moveFail + renameFail
    }

    /** 파일 정리 도구인가 (mkdir · move_file · rename_file) */
    fun isFileOrganizeTool(action: String): Boolean = action.trim().lowercase() in FILE_TOOLS

    /** (도구 이름, 성공 여부) 목록에서 mkdir · move_file · rename_file 성공/실패 횟수를 센다 */
    fun count(calls: List<Pair<String, Boolean>>): Counts {
        var mkdirOk = 0; var moveOk = 0; var renameOk = 0
        var mkdirFail = 0; var moveFail = 0; var renameFail = 0
        for ((rawName, ok) in calls) {
            when (rawName.trim().lowercase()) {
                "mkdir" -> if (ok) mkdirOk++ else mkdirFail++
                "move_file" -> if (ok) moveOk++ else moveFail++
                "rename_file" -> if (ok) renameOk++ else renameFail++
            }
        }
        return Counts(mkdirOk, moveOk, renameOk, mkdirFail, moveFail, renameFail)
    }

    /** 사람이 읽는 한 줄 요약: "폴더 생성 2개 · 파일 이동 5개 · 이름 변경 3개" */
    fun summaryLine(c: Counts): String =
        "폴더 생성 ${c.mkdirOk}개 · 파일 이동 ${c.moveOk}개 · 이름 변경 ${c.renameOk}개"

    /** 완료 · 이동 · 분류 · 정리 · 이름 변경을 실제로 했다고 주장하는 문구인가 */
    private val completionRe = Regex(
        "(?:이동|분류|정리|이름\\s*변경|변경|작업)\\s*(?:완료|했|됨|되었|됐)|" +
            "완료\\s*(?:했|됐|됨|되었)|" +
            "정리했|정리해\\s*(?:뒀|놓|두)|분류했|분류해\\s*(?:뒀|놓|두)|" +
            "이동했|이동시켰|옮겼|옮겨\\s*(?:뒀|놓|두)|" +
            "바꿨어|바꿨습니다|바꿨음|이름\\s*바꿨|변경했|끝냈|마쳤"
    )

    fun claimsCompletion(answer: String): Boolean {
        val t = answer.trim()
        if (t.isEmpty()) return false
        return completionRe.containsMatchIn(t)
    }

    /** 0건인데 완료라고 보고할 때 덧붙이는 정직 안내의 기본 문구 */
    const val ZERO_MOVE_NOTICE =
        "실제로 옮기거나 바꾼 파일은 0개입니다 (이유: 권한 부족 또는 이동·이름 변경 도구 미호출 등)."

    /** 0건 정직 안내 — 이미 만든 폴더·실패 횟수에 맞춰 이유를 덧붙인다 */
    fun zeroMoveNotice(c: Counts): String {
        val extra = when {
            c.mkdirOk > 0 -> " 폴더는 ${c.mkdirOk}개 만들었지만 파일 이동·이름 변경은 성공하지 못했습니다."
            c.failed > 0 -> " 실패한 파일 도구 호출이 ${c.failed}건 있었습니다."
            else -> " list_files 로 대상 폴더를 끝까지 확인한 뒤 다시 시도해 주세요."
        }
        return ZERO_MOVE_NOTICE + extra
    }

    /**
     * 파일 정리 작업인데 move_file · rename_file 성공이 0건인데도 "이동 완료" · "분류 완료" · "정리했어" 같은
     * 완료 문구를 쓰면, 거짓 완료 보고를 막기 위해 정직한 0건 안내를 덧붙인다.
     *  - 파일 정리 작업이 아니거나, 실제로 옮기거나 바꾼 파일이 1건 이상이면 원래 답을 그대로 둔다.
     *  - 완료 문구가 없으면(이미 "실패했습니다"처럼 정직한 답이면) 그대로 둔다.
     */
    fun honestAnswer(answer: String, counts: Counts, fileOrganizeTask: Boolean): String {
        if (!fileOrganizeTask) return answer
        if (!counts.hasZeroMoves) return answer
        if (!claimsCompletion(answer)) return answer
        if (answer.contains("옮기거나 바꾼 파일은 0개")) return answer
        return answer.trimEnd() + "\n\n" + zeroMoveNotice(counts)
    }
}
