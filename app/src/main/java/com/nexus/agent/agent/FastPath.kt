package com.nexus.agent.agent

/**
 * 간단한 명령은 AI 를 부르지 않고 바로 처리한다 (응답 0초).
 * 예) "유튜브 열어줘", "타이머 5분", "오후 3시 반에 알람 맞춰줘"
 * 조금이라도 애매하면 null 을 돌려주고 AI 에게 맡긴다.
 */
object FastPath {

    enum class SearchTarget(val label: String) { YOUTUBE("유튜브"), CHROME("크롬") }

    sealed interface Cmd {
        data class OpenApp(val name: String) : Cmd
        data class Timer(val seconds: Int) : Cmd
        data class Alarm(val hour: Int, val minute: Int) : Cmd
        data class Search(val query: String, val target: SearchTarget) : Cmd
    }

    private val tail = "\\s*(?:줘|주세요|줄래|줄래요|줘요|봐|봐줘|라)?\\s*[.!?~]*\\s*$"

    private val openRe = Regex(
        "^\\s*(.{1,24}?)\\s*(?:앱|어플|애플리케이션)?\\s*(?:을|를|좀)?\\s*(?:좀\\s*)?" +
            "(?:열어|켜|실행해|실행시켜|띄워|틀어)$tail"
    )
    private val openRe2 = Regex("^\\s*(.{1,24}?)\\s*(?:앱|어플)?\\s*(?:실행|열기|켜기)\\s*[.!?]*\\s*$")

    private val timerRe = Regex(
        "^\\s*(?:타이머\\s*)?(?:(\\d{1,2})\\s*시간\\s*)?(?:(\\d{1,3})\\s*분\\s*)?(?:(\\d{1,3})\\s*초\\s*)?(?:짜리\\s*)?" +
            "(?:타이머)?\\s*(?:을|를)?\\s*(?:맞춰|설정해|켜|시작해|돌려|해)?$tail"
    )

    private val alarmRe = Regex(
        "^\\s*(?:내일\\s*)?(?:(오전|오후|아침|저녁|밤|새벽)\\s*)?(\\d{1,2})\\s*시\\s*(?:(\\d{1,2})\\s*분|(반))?\\s*(?:에)?\\s*" +
            "알람\\s*(?:을|를)?\\s*(?:맞춰|설정해|켜|해|맞춰놔|맞춰놓아)?$tail"
    )
    private val alarmRe2 = Regex(
        "^\\s*알람\\s*(?:내일\\s*)?(?:(오전|오후|아침|저녁|밤|새벽)\\s*)?(\\d{1,2})\\s*시\\s*(?:(\\d{1,2})\\s*분|(반))?\\s*(?:에|으로|로)?\\s*" +
            "(?:맞춰|설정해|켜|해)?$tail"
    )

    /** "유튜브에서 OO 검색" / "크롬에서 OO 검색" 같은 단순 검색 명령 */
    private val searchRe = Regex(
        "^\\s*(유튜브|크롬)\\s*에서\\s+(.{1,60}?)\\s*(?:을|를)?\\s*검색\\s*(?:해)?\\s*" + tail
    )

    /** 앱 이름 자리에 오면 단순 명령이 아니라고 보는 말들 */
    private val notSimple = listOf("에서", "하고", "해서", "다음", "검색", "찾아", "보내", "에게", "한테", "으로", "그리고", "후에")

    fun match(text: String): Cmd? {
        val t = text.trim()
        if (t.length > 40 || t.contains('\n')) return null

        if (t.contains("타이머")) {
            timerRe.matchEntire(t)?.let { m ->
                val h = m.groupValues[1].toIntOrNull() ?: 0
                val mi = m.groupValues[2].toIntOrNull() ?: 0
                val s = m.groupValues[3].toIntOrNull() ?: 0
                val total = h * 3600 + mi * 60 + s
                if (total in 1..86_400) return Cmd.Timer(total)
            }
            return null
        }
        if (t.contains("알람")) {
            val m = alarmRe.matchEntire(t) ?: alarmRe2.matchEntire(t) ?: return null
            val part = m.groupValues[1]
            var h = m.groupValues[2].toIntOrNull() ?: return null
            val mi = m.groupValues[3].toIntOrNull() ?: if (m.groupValues[4] == "반") 30 else 0
            if (h > 23 || mi > 59) return null
            when (part) {
                "오후", "저녁" -> if (h in 1..11) h += 12
                "밤" -> if (h == 12) h = 0 else if (h in 1..11 && h >= 6) h += 12
                "오전", "아침", "새벽" -> if (h == 12) h = 0
            }
            return Cmd.Alarm(h, mi)
        }
        searchRe.matchEntire(t)?.let { m ->
            val app = m.groupValues[1]
            val q = m.groupValues[2].trim().trimEnd('을', '를').trim()
            if (q.isNotEmpty() && q.length <= 60 && notSimple.none { q.contains(it) }) {
                return Cmd.Search(q, if (app == "유튜브") SearchTarget.YOUTUBE else SearchTarget.CHROME)
            }
        }
        val m = openRe.matchEntire(t) ?: openRe2.matchEntire(t) ?: return null
        val name = m.groupValues[1].trim().trimEnd('을', '를', '좀').trim()
        if (name.length < 2 || notSimple.any { name.contains(it) } || name.count { it == ' ' } > 2) return null
        return Cmd.OpenApp(name)
    }
}
