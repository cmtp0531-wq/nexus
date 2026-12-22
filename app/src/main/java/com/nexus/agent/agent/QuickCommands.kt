package com.nexus.agent.agent

/**
 * 1.0.52 — AI 를 부르지 않고 바로 실행하는 태블릿 조작 명령 (순수 해석 로직 · 단위 테스트 대상).
 *
 * "뒤로 가", "아래로 내려", "확인 눌러", "볼륨 올려" 같은 말은 AI 왕복(1~3초) 없이 0초에 실행한다.
 * 조금이라도 애매하면 null 을 돌려주고 AI 조작 루프에 맡긴다.
 */
object QuickCommands {

    enum class Global { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, SCREENSHOT, LOCK }
    enum class Media { PLAY, PAUSE, NEXT, PREVIOUS }
    enum class Dir(val key: String) { DOWN("down"), UP("up"), LEFT("left"), RIGHT("right") }

    sealed interface Cmd {
        data class Press(val what: Global) : Cmd
        /** [times] 번 밀기. [toEnd] 면 더 움직이지 않을 때까지 */
        data class Scroll(val dir: Dir, val times: Int = 1, val toEnd: Boolean = false) : Cmd
        /** [percent] 가 있으면 그 값으로, 없으면 [delta] 단계만큼 */
        data class Volume(val delta: Int = 0, val percent: Int? = null) : Cmd
        data class Playback(val what: Media) : Cmd
        data class Torch(val on: Boolean) : Cmd
        data class Tap(val label: String, val long: Boolean = false) : Cmd
        data class Type(val text: String) : Cmd
        /** 앱 안 검색 결과를 바로 연다 */
        data class Search(val query: String, val site: Site) : Cmd
    }

    enum class Site(val label: String, val pkg: String, val url: String) {
        YOUTUBE("유튜브", "com.google.android.youtube", "https://www.youtube.com/results?search_query="),
        GOOGLE("구글", "com.android.chrome", "https://www.google.com/search?q="),
        NAVER("네이버", "com.nhn.android.search", "https://m.search.naver.com/search.naver?query="),
        MAPS("지도", "com.google.android.apps.maps", "https://www.google.com/maps/search/?api=1&query="),
        PLAY("플레이스토어", "com.android.vending", "https://play.google.com/store/search?c=apps&q="),
    }

    private const val END = "\\s*(?:줘요?|주세요|줄래요?|줘봐|봐요?|봐줘|라|요)?\\s*[.!~]*$"
    private fun re(body: String) = Regex("^\\s*(?:좀\\s*)?$body$END")

    private val press = listOf(
        re("(?:뒤로\\s*(?:가기?|가줘|돌아가)?|이전\\s*화면(?:으로)?\\s*(?:가|돌아가)?)") to Global.BACK,
        re("(?:홈\\s*화면?(?:으로)?|홈으로|바탕\\s*화면(?:으로)?)\\s*(?:가|나가|이동해|돌아가)?") to Global.HOME,
        re("(?:최근\\s*앱(?:들)?|앱\\s*전환\\s*화면|멀티태스킹)\\s*(?:을|를)?\\s*(?:보여|열어|띄워)?") to Global.RECENTS,
        re("(?:알림\\s*창?|상단\\s*바)\\s*(?:을|를)?\\s*(?:내려|열어|보여|펼쳐)") to Global.NOTIFICATIONS,
        re("(?:빠른\\s*설정(?:\\s*창)?|퀵\\s*패널)\\s*(?:을|를)?\\s*(?:내려|열어|보여|펼쳐)") to Global.QUICK_SETTINGS,
        re("(?:스크린\\s*샷|화면\\s*캡처|캡처)\\s*(?:을|를)?\\s*(?:찍어|해|떠)?") to Global.SCREENSHOT,
        re("화면\\s*(?:을|를)?\\s*(?:잠가|잠궈|꺼)") to Global.LOCK,
    )

    private val scrollEnd = re("(?:맨|제일|끝까지)\\s*(위|아래)(?:로|까지)?\\s*(?:스크롤\\s*해?|올려|내려|가|이동해)?")
    private val scroll = re("(?:(?:화면|페이지)(?:을|를)?\\s*)?(위|아래|왼쪽|오른쪽|밑)(?:으로|로)?\\s*(?:조금\\s*|더\\s*|한\\s*번\\s*더\\s*)?(?:스크롤\\s*해?|내려|올려|넘겨|밀어)")
    private val scrollShort = re("(?:화면|페이지|스크롤)?(?:을|를)?\\s*(?:조금\\s*|더\\s*)?(내려|올려|넘겨)")

    private val volUp = re("(?:볼륨|소리|음량)(?:을|를)?\\s*(?:조금\\s*|좀\\s*|더\\s*)*(?:올려|높여|키워|크게\\s*(?:해)?)")
    private val volDown = re("(?:볼륨|소리|음량)(?:을|를)?\\s*(?:조금\\s*|좀\\s*|더\\s*)*(?:내려|낮춰|줄여|작게\\s*(?:해)?)")
    private val volSet = re("(?:볼륨|소리|음량)(?:을|를)?\\s*(\\d{1,3})\\s*(?:%|퍼센트|프로)?\\s*(?:으로|로)?\\s*(?:맞춰|설정해|해|올려|내려)?")
    private val mute = re("(?:음소거\\s*(?:해)?|(?:볼륨|소리|음량)(?:을|를)?\\s*(?:꺼|없애))")

    private val media = listOf(
        re("(?:음악|노래|영상)?(?:을|를)?\\s*(?:일시\\s*정지|멈춰|정지)\\s*(?:해)?") to Media.PAUSE,
        re("(?:음악|노래|영상)?(?:을|를)?\\s*(?:다시\\s*)?재생\\s*(?:해)?") to Media.PLAY,
        re("다음\\s*(?:곡|노래)(?:으로)?\\s*(?:틀어|넘겨|재생해)?") to Media.NEXT,
        re("(?:이전|앞)\\s*(?:곡|노래)(?:으로)?\\s*(?:틀어|넘겨|재생해)?") to Media.PREVIOUS,
    )

    private val torch = re("(?:손전등|플래시|후레쉬|후레시)(?:을|를)?\\s*(켜|꺼)")
    private val tapQuoted = re("[\"'“‘「](.{1,30})[\"'”’」]\\s*(?:버튼|메뉴|탭|아이콘|항목)?\\s*(?:을|를)?\\s*(길게\\s*)?(?:눌러|클릭해|탭해|터치해|선택해)")
    private val tap = re("(.{1,20}?)\\s*(?:버튼|메뉴|탭|아이콘|항목)?\\s*(?:을|를)?\\s*(길게\\s*)?(?:눌러|클릭해|탭해|터치해)")
    private val typeQuoted = re("[\"'“‘「](.{1,300})[\"'”’」]\\s*(?:이?라고\\s*|을\\s*|를\\s*)?(?:입력해|써|적어|타이핑해)")

    private val search = Regex(
        "^\\s*(유튜브|크롬|구글|네이버|지도|구글\\s*맵|플레이\\s*스토어)\\s*(?:앱)?\\s*(?:에서|에|을|를)?\\s*(?:열어서|열고|켜서|켜고|들어가서|가서|에서)?\\s+(.{1,50}?)\\s*(?:을|를)?\\s*(?:검색\\s*(?:해)?|찾아)$END"
    )

    /** 이 말이 대상에 섞이면 단순 누르기가 아니다 */
    private val notTarget = listOf("에서", "하고", "해서", "다음에", "그리고", "한테", "에게", "거기", "그거", "이거", "저거", "첫", "번째", "아무", "맨", "모두", "전부")

    fun match(text: String): Cmd? {
        val t = text.trim()
        if (t.isEmpty() || t.length > 120 || t.contains('\n')) return null

        typeQuoted.matchEntire(t)?.let { return Cmd.Type(it.groupValues[1]) }
        if (t.length > 64) return null

        press.firstOrNull { it.first.matches(t) }?.let { return Cmd.Press(it.second) }

        volSet.matchEntire(t)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return null
            if (n in 0..100) return Cmd.Volume(percent = n)
        }
        if (mute.matches(t)) return Cmd.Volume(percent = 0)
        if (volUp.matches(t)) return Cmd.Volume(delta = 2)
        if (volDown.matches(t)) return Cmd.Volume(delta = -2)

        torch.matchEntire(t)?.let { return Cmd.Torch(it.groupValues[1] == "켜") }
        scrollEnd.matchEntire(t)?.let { return Cmd.Scroll(if (it.groupValues[1] == "위") Dir.UP else Dir.DOWN, toEnd = true) }
        scroll.matchEntire(t)?.let { m ->
            return Cmd.Scroll(
                when (m.groupValues[1]) { "위" -> Dir.UP; "왼쪽" -> Dir.LEFT; "오른쪽" -> Dir.RIGHT; else -> Dir.DOWN }
            )
        }
        scrollShort.matchEntire(t)?.let { m ->
            return Cmd.Scroll(when (m.groupValues[1]) { "올려" -> Dir.UP; "넘겨" -> Dir.RIGHT; else -> Dir.DOWN })
        }
        media.firstOrNull { it.first.matches(t) }?.let { return Cmd.Playback(it.second) }

        search.matchEntire(t)?.let { m ->
            val q = m.groupValues[2].trim().trimEnd('을', '를').trim()
            if (q.isNotEmpty() && listOf("다음", "그리고", "보내", "틀어", "재생").none { q.contains(it) }) {
                val site = when (m.groupValues[1].replace(" ", "")) {
                    "유튜브" -> Site.YOUTUBE
                    "네이버" -> Site.NAVER
                    "지도", "구글맵" -> Site.MAPS
                    "플레이스토어" -> Site.PLAY
                    else -> Site.GOOGLE
                }
                return Cmd.Search(q, site)
            }
        }

        tapQuoted.matchEntire(t)?.let { m -> return tapOf(m.groupValues[1], m.groupValues[2].isNotBlank()) }
        tap.matchEntire(t)?.let { m ->
            val label = m.groupValues[1].trim()
            if (label.length >= 2 && label.count { it == ' ' } <= 2 && notTarget.none { label.contains(it) }) {
                return tapOf(label, m.groupValues[2].isNotBlank())
            }
        }
        return null
    }

    /** 결제·삭제·전송처럼 되돌리기 어려운 버튼은 글자만 보고 바로 누르지 않는다 (AI 가 화면을 확인하고 누른다) */
    private fun tapOf(label: String, long: Boolean): Cmd? {
        val l = label.trim()
        // 대화창의 '취소'는 안전한 버튼이다. '예약 취소'처럼 무엇을 취소하는지 붙은 말만 AI 가 확인한다
        if (l.isEmpty() || (l != "취소" && ActionRouteCache.isRisky(l, ""))) return null
        return Cmd.Tap(l, long)
    }
}

/**
 * 1.0.52 — 화면 요소를 글자로 찾기 (순수 로직).
 * 번호 대신 글자로 찾으면, 화면이 바뀌어 번호가 달라져도 AI 에게 다시 묻지 않고 이어서 누를 수 있다.
 */
object LabelMatcher {

    data class Item(val index: Int, val text: String, val viewId: String, val clickable: Boolean, val area: Int = 0)

    private fun norm(s: String): String = s.lowercase().replace(Regex("[\\s\"'“”‘’·.,:!?()\\[\\]]"), "")

    /** 0 = 안 맞음. 클수록 잘 맞음 */
    fun score(label: String, item: Item): Int {
        val want = norm(label)
        if (want.isEmpty()) return 0
        val parts = item.text.split(" / ").map { norm(it) }.filter { it.isNotEmpty() }
        val whole = norm(item.text)
        val id = norm(item.viewId.replace('_', ' '))
        val base = when {
            parts.any { it == want } || whole == want -> 100
            parts.any { it.startsWith(want) } -> 78
            whole.contains(want) -> 60 - (whole.length - want.length).coerceIn(0, 30) / 2
            want.length >= 3 && parts.any { it.length >= 2 && want.contains(it) && it.length * 2 >= want.length } -> 42
            id.isNotEmpty() && (id == want || (want.length >= 4 && id.contains(want))) -> 45
            else -> 0
        }
        if (base == 0) return 0
        return base + if (item.clickable) 12 else 0
    }

    /** 가장 잘 맞는 요소. [strict] 면 1등과 2등이 비슷할 때(어느 것인지 애매할 때) null */
    fun best(label: String, items: List<Item>, strict: Boolean = false, minScore: Int = 45): Item? {
        val ranked = items.map { it to score(label, it) }.filter { it.second >= minScore }
            .sortedWith(compareByDescending<Pair<Item, Int>> { it.second }.thenBy { it.first.area }.thenBy { it.first.index })
        val top = ranked.firstOrNull() ?: return null
        if (strict) {
            val second = ranked.drop(1).firstOrNull { it.first.text != top.first.text }
            if (second != null && second.second >= top.second - 4 && top.second < 100) return null
        }
        return top.first
    }
}
