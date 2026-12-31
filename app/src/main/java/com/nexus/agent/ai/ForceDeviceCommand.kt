package com.nexus.agent.ai

/**
 * 1.0.99 — 강제 화면/도구 조작 호출어 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 지시: "그럼 걍 호출어 만들어서 화면 조작 ai가 그대로 판단하게 해"
 *  → 말로 시킨 짧은 구어체 명령이 잡담·대화 경로로 새는 것을 막기 위해, 문장 맨 앞에 붙인 호출어
 *    (`/조작`, `!조작`, `/제어`, `/실행`, `/기기`, `조작:`, `명령:`, `조작해:`, `녹스 조작` …)를 떼고
 *    **나머지 본문을 무조건 기기 도구 실행 경로(runDevice)로 직결**한다.
 *   - 앞뒤 공백·대소문자 무시
 *   - 호출어만 있고 본문이 비어 있으면 forced=true · body="" 로 돌려주고, 호출어 안내 문구를 보여 준다
 */
object ForceDeviceCommand {

    /** 인식하는 호출어 (긴 것부터 매칭한다) */
    val PREFIXES: List<String> = listOf(
        "/조작", "!조작", "!control", "/control", "/제어", "/실행", "/기기", "/device", "/nox",
        "조작해:", "조작해：", "녹스 조작", "녹스조작", "조작:", "조작：", "명령:", "명령：",
    ).sortedByDescending { it.length }

    /** 호출어만 치고 본문을 비워 보냈을 때의 안내 (예시 포함) */
    const val EMPTY_BODY_NOTICE = "조작 호출어 뒤에 할 일을 적어 줘. 예: /조작 파일정리해줘"

    /** 입력창 placeholder 용 짧은 예시 */
    const val PLACEHOLDER_HINT = "무엇이든 물어보세요 · 강제 조작은 /조작 파일정리해줘"

    data class Parsed(val forced: Boolean, val body: String, val prefix: String)

    /** 문장 맨 앞의 강제 조작 호출어를 떼고 나머지 본문을 돌려준다. 호출어가 없으면 forced=false · body=원문 */
    fun parse(text: String): Parsed {
        val raw = text.trim()
        if (raw.isEmpty()) return Parsed(false, "", "")
        val low = raw.lowercase()
        for (p in PREFIXES) {
            val pl = p.lowercase()
            if (!low.startsWith(pl)) continue
            var rest = raw.substring(p.length)
            // 호출어 바로 뒤에 붙은 콜론·공백은 구분자로 본다 ("/조작: 파일정리해줘" 도 허용)
            rest = rest.trimStart(':', '：', ' ', '\t', '\n')
            return Parsed(true, rest.trim(), p)
        }
        return Parsed(false, raw, "")
    }

    fun isForced(text: String): Boolean = parse(text).forced
}
