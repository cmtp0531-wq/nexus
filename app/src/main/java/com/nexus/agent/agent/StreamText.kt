package com.nexus.agent.agent

/**
 * 1.0.52 — 쓰는 중인 답을 화면에 보여 줄 모양으로 다듬는 순수 로직.
 * 아직 닫히지 않은 코드·표·명령 블록의 기호가 그대로 보였다가 끝나면 갑자기 모양이 바뀌던 것을 없앤다.
 */
object StreamText {
    /** [text] 는 바로 그릴 마크다운, [pending] 은 아직 만드는 중인 것의 이름 (없으면 빈 글) */
    data class View(val text: String, val pending: String = "")

    private val names = listOf("widget" to "위젯", "sim" to "시뮬레이션", "chart" to "도표", "quiz_mc" to "문제", "quiz_sa" to "문제", "steps" to "목록", "callout" to "안내", "spoiler" to "힌트")
    // 안드로이드의 정규식 엔진은 짝 없는 } 를 문법 오류로 보고 앱을 멈춘다. PC 테스트에서는 드러나지 않으니 반드시 \\} 로 쓴다
    private val boxOpen = Regex("\\{boxstart:?([^}\\n]*)\\}\\s*")
    private val boxClose = Regex("\\s*\\{\\s*(?:boxend|/\\s*boxstart)\\s*\\}")
    // 1.0.60 — `<tts_script>`·`【tts_script】`·`(tts_script)`·`[tts-script]`·`[tts script]`·`tts_script:` 등
    // 쓰는 중인 TTS 대본 태그 꼬리가 화면에 한 글자도 보이지 않게 막는다.
    // 1.0.61 — 앞뒤 괄호를 섞어 쓴 혼종 괄호(`[tts_script>` · `<tts_script]` · `【tts_script>` · `(tts_script]` …)까지
    // 괄호 종류를 따지지 않고 인식해 한 글자도 남기지 않는다.
    private const val BR_OPEN = "[\\[<(<（【{［＜〔]"
    private const val BR_CLOSE = "[\\]>)）】}］＞〕]"
    private val tail = Regex(
        "(?:" +
            "\\[(?:mood|react)[^\\]\\n]*" +
            "|" + BR_OPEN + "[ \\t]*/?" + "[ \\t]*(?:tts|voice|음성[ \\t]*대본)[^\\n]*?(?:" + BR_CLOSE + "|$)" +
            "|" + BR_OPEN + "[ \\t]*/?" + "[ \\t]*(?:tts|voice|음성[ \\t]*대본)[^\\n]*" +
            "|(?:^|\\n)[ \\t]*(?:tts[-_ ]?script|voice[-_ ]?script|음성[ \\t]*대본)[^\\n]*$" +
            "|\\{/?[A-Za-z_]{0,12}(?::[^}\\n]*)?" +
            "|</?(?:bubble|plan)?" +
            "|`{1,2}|\\*{1,3}|\\[$)",
    )

    fun view(raw: String): View {
        var t = Prompt.stripMoodTags(com.nexus.agent.voice.VoiceTuning.splitDisplayAndScript(raw).displayText)
        t = t.replace(Regex("\\[react:[^\\]\\n]*]"), "")
        // 1.0.124 — <bubble> 태그(완성·미완성 조각 포함)가 스트리밍 중에도 화면에 글자로 비치지 않는다
        t = BubbleTags.stripStreaming(t.replace(Regex("(?i)</?bubble>"), "\n"))
        var pending = ""
        // 닫히지 않은 코드 블록은 접어 두고 몇 줄 썼는지만 알린다
        val fences = Regex("```").findAll(t).toList()
        if (fences.size % 2 == 1) {
            val at = fences.last().range.first
            pending = "코드 쓰는 중 · ${t.substring(at).count { it == '\n' }}줄"
            t = t.substring(0, at)
        }
        for ((tag, label) in names) {
            val open = Regex("\\{$tag(?::[^}\\n]*)?\\}", RegexOption.IGNORE_CASE)
            val close = Regex("\\{/$tag\\}", RegexOption.IGNORE_CASE)
            while (true) {
                val m = open.find(t) ?: break
                val end = close.find(t, m.range.last + 1)
                if (end == null) {
                    pending = "$label 만드는 중"
                    t = t.substring(0, m.range.first)
                    break
                }
                // 다 만든 블록도 답이 끝난 뒤 한 번에 그린다 (쓰는 동안 위젯을 매번 새로 띄우지 않는다)
                t = t.substring(0, m.range.first) + "\n*$label*\n" + t.substring(end.range.last + 1)
            }
        }
        t = boxOpen.replace(t) { m -> m.groupValues[1].trim().let { if (it.isEmpty()) "" else "### $it\n\n" } }
        t = boxClose.replace(t, "")
        // 쓰다 만 표의 마지막 줄은 다 쓸 때까지 감춘다
        val lastLine = t.substringAfterLast('\n')
        if (lastLine.trimStart().startsWith("|")) {
            val before = t.dropLast(lastLine.length).trimEnd('\n').substringAfterLast('\n')
            val want = if (before.trimStart().startsWith("|")) before.count { it == '|' } else 2
            if (!lastLine.trimEnd().endsWith("|") || lastLine.count { it == '|' } < want) t = t.dropLast(lastLine.length)
        }
        t = tail.replace(t.trimEnd(' '), "")
        return View(t.trimEnd(), pending)
    }
}
