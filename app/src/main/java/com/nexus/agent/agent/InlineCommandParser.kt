package com.nexus.agent.agent

/**
 * 1.0.80 — 인라인 3중 괄호 명령 태그 파서 (순수 Kotlin · 단위 테스트 대상).
 *
 *  사용자 제보: "음성 통화중에 화면 조작하는데 바로바로 안돼서 … 명령어를 복잡하게 만들어야지.
 *  ({({({open 설정})})}) 이런식으로 이런게 답변에 포함되어있으면 그걸 인식해서 하면돼잖아."
 *
 *  - AI 답변 안에 `({({({open 설정})})})` 처럼 3중 괄호로 감싼 명령이 들어 있으면 정확히 파싱한다.
 *  - 화면 자막·말풍선·TTS 에서는 완성된 태그와 스트리밍 중 미완성 꼬리(`({({({`, `({({`, `({(`)를 모두 제거한다.
 *  - 태그 본문은 공백으로 구분된 명령 + 인자이며 대소문자를 구분하지 않는다.
 */
object InlineCommandParser {

    /** 태그 여는 꼬리 · 닫는 꼬리 */
    const val OPEN = "({({({"
    const val CLOSE = "})})})"

    /** 완성된 3중 괄호 태그: `({({({ ... })})})` */
    private val tagRegex = Regex("""\(\{\(\{\(\{([\s\S]*?)\}\)\}\)\}\)""")

    /** 스트리밍 중 잘린 열림 접두사 길이순 */
    private val openPrefixes = listOf("({({({", "({({(", "({({", "({(", "({", "(")

    /** 인라인 명령 한 개 */
    sealed interface Command {
        /** 앱 열기: `open 설정` */
        data class OpenApp(val name: String) : Command
        /** URL 열기: `open_url https://…` */
        data class OpenUrl(val url: String) : Command
        /** 검색: `search 유튜브 고양이` · 사이트는 youtube/google/naver/maps/play */
        data class Search(val query: String, val site: String = "google") : Command
        /** 화면의 글자를 눌러라: `tap 검색` */
        data class Tap(val label: String) : Command
        /** 글자 입력: `type 안녕` */
        data class Type(val text: String) : Command
        object Back : Command
        object Home : Command
        object Recents : Command
        object Notifications : Command
        object QuickSettings : Command
        object Screenshot : Command
        object Lock : Command
        /** 기기 설정 화면 열기: `settings` */
        object OpenSettings : Command
        /** 잠금해제: `unlock` · `잠금해제` */
        object Unlock : Command
        /** 스크롤: `scroll down 2` */
        data class Scroll(val direction: String, val times: Int = 1) : Command
        /** 볼륨: `volume up|down|mute|<0~100>` */
        data class Volume(val direction: String, val percent: Int? = null) : Command
        data class Alarm(val hour: Int, val minute: Int) : Command
        /** 타이머(초): `timer 300` */
        data class Timer(val seconds: Int) : Command
        /** 손전등: `torch on|off` */
        data class Torch(val on: Boolean) : Command
        /** 미디어: `play|pause|next|prev` */
        data class Media(val action: String) : Command
        /** 1.0.85 — 시선 마우스: `gaze on|off` · `시선마우스 켜|꺼` · `시선 마우스 켜|꺼` */
        data class GazeCursor(val on: Boolean) : Command
        /** 1.0.88 — 공중 손 제스처: `hand on|off` · `손마우스 켜|꺼` · `공중손 켜|꺼` · `에어마우스 on|off` */
        data class HandAir(val on: Boolean) : Command
    }

    /** 태그 하나의 원문 위치와 파싱 결과 */
    data class Tag(val raw: String, val body: String, val start: Int, val end: Int, val command: Command?)

    /** 답변 안에 완성된 모든 태그를 순서대로 돌려준다 */
    fun extractTags(text: String): List<Tag> {
        if (text.isEmpty()) return emptyList()
        return tagRegex.findAll(text).map { m ->
            val body = m.groupValues[1].trim()
            Tag(m.value, body, m.range.first, m.range.last + 1, parse(body))
        }.toList()
    }

    /** 답변 안에 완성된 명령 태그만 파싱해 돌려준다 (모르는 명령은 건너뛴다) */
    fun extractCommands(text: String): List<Command> = extractTags(text).mapNotNull { it.command }

    /**
     * 화면 자막·말풍선·TTS 용 텍스트에서 완성된 태그와 스트리밍 중 미완성 꼬리를 완전히 제거한다.
     *  - `({({({open 설정})})})` → ""
     *  - `안녕 ({({({open 설정})})}) 반가워` → "안녕 반가워"
     *  - `안녕 ({({({open` → "안녕"
     */
    fun stripTags(text: String): String {
        if (text.isEmpty()) return text
        var out = tagRegex.replace(text, " ")
        // 스트리밍 중인 미완성 열림 꼬리(`({({({op` · `({({({` · `({({` · `({(` · `({`)는 마지막 "({" 부터 잘라 낸다
        //  (완성된 태그는 위에서 이미 지웠으므로 여기 남은 "({" 는 아직 닫히지 않은 명령 태그다)
        val openAt = out.indexOf(OPEN.substring(0, 2))
        if (openAt >= 0) out = out.substring(0, openAt)
        // 줄바꿈은 유지하되 태그 자리에 생긴 과도한 공백만 정리
        out = out.replace(Regex("[ \\t]{2,}"), " ").trim()
        return out
    }

    /** 태그 본문 하나를 명령으로 해석한다. 알 수 없는 명령이면 null */
    fun parse(raw: String): Command? {
        val body = raw.trim().trim('`', '"', '\'')
        if (body.isEmpty()) return null
        val parts = body.split(Regex("\\s+"))
        val head = parts[0].lowercase()
        val rest = body.substring(parts[0].length).trim()
        val restNoQuote = rest.trim('"', '\'')

        return when (head) {
            "open", "열어", "열기", "실행", "launch" -> parseOpen(restNoQuote)
            "open_url", "url", "link" -> restNoQuote.takeIf { it.isNotBlank() }?.let { Command.OpenUrl(it) }
            "settings", "설정" -> Command.OpenSettings
            "unlock", "잠금해제", "잠금해제해", "해제" -> Command.Unlock
            "back", "뒤로", "뒤로가기" -> Command.Back
            "home", "홈", "홈으로" -> Command.Home
            "recents", "최근앱", "최근앱목록" -> Command.Recents
            "notifications", "알림", "알림창" -> Command.Notifications
            "quick_settings", "퀵설정", "빠른설정" -> Command.QuickSettings
            "screenshot", "스크린샷", "화면캡처", "캡처" -> Command.Screenshot
            "lock", "화면잠금", "잠금" -> Command.Lock
            "tap", "click", "터치", "누르기", "눌러" -> restNoQuote.takeIf { it.isNotBlank() }?.let { Command.Tap(it) }
            "type", "input", "입력", "타이핑" -> restNoQuote.takeIf { it.isNotBlank() }?.let { Command.Type(it) }
            "scroll", "스크롤" -> parseScroll(rest)
            "volume", "vol", "볼륨" -> parseVolume(rest.lowercase())
            "alarm", "알람" -> parseAlarm(rest)
            "timer", "타이머" -> parseTimer(rest)
            "torch", "flash", "손전등" -> parseTorch(rest.lowercase())
            "search", "검색" -> parseSearch(rest, hasSiteToken = true)
            "play", "pause", "next", "prev", "previous", "재생", "일시정지", "다음곡", "이전곡" -> parseMedia(head, rest.lowercase())
            "gaze", "gaze_cursor", "gazecursor", "시선마우스", "시선" -> parseGaze(rest.lowercase())
            "hand", "hand_air", "handair", "손마우스", "공중손", "에어마우스" -> parseHand(rest.lowercase())
            "open_settings" -> Command.OpenSettings
            "화면열어", "화면열기" -> Command.Unlock
            else -> {
                // "설정 열어" / "잠금해제 해줘" 처럼 두 단어로 온 경우
                val lower = body.lowercase()
                when {
                    lower.startsWith("잠금해제") || lower.startsWith("잠금 해제") || lower.startsWith("unlock") -> Command.Unlock
                    lower.startsWith("화면 열어") || lower.startsWith("화면열어") -> Command.Unlock
                    lower.startsWith("설정 열") || lower == "설정 설정" -> Command.OpenSettings
                    // 1.0.85 — 시선마우스켜 · 시선마우스꺼 처럼 붙여 쓴 인라인 명령
                    lower.startsWith("시선마우스") || lower.startsWith("시선 마우스") || lower.startsWith("gaze") -> parseGaze(lower)
                    // 1.0.88 — 손마우스 켜|꺼 · 손 마우스 켜|꺼 · 공중 손 제스처 켜|꺼 · 에어마우스 on|off · hand on|off
                    lower.startsWith("손마우스") || lower.startsWith("손 마우스") || lower.startsWith("공중손") ||
                        lower.startsWith("공중 손") || lower.startsWith("에어마우스") || lower.startsWith("에어 마우스") ||
                        lower.startsWith("hand") -> parseHand(lower)
                    lower.startsWith("검색 ") -> parseSearch(rest.takeIf { false } ?: body.substring(2).trim(), hasSiteToken = false)
                    else -> null
                }
            }
        }
    }

    private fun looksLikeUrl(s: String): Boolean =
        Regex("^(https?://|www\\.)", RegexOption.IGNORE_CASE).containsMatchIn(s) ||
            Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+(/.*)?$", RegexOption.IGNORE_CASE).matches(s)

    private fun parseOpen(rest: String): Command? {
        val target = rest.trim().trim('"', '\'')
        if (target.isEmpty()) return null
        val low = target.lowercase()
        if (looksLikeUrl(target)) return Command.OpenUrl(target)
        if (low == "설정" || low == "settings" || low == "설정화면" || low == "시스템 설정" || low == "system settings") return Command.OpenSettings
        return Command.OpenApp(target)
    }

    private fun parseScroll(rest: String): Command {
        val toks = rest.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        val dir = when (toks.firstOrNull()) {
            "up", "위", "위로" -> "up"
            "left", "왼쪽" -> "left"
            "right", "오른쪽" -> "right"
            else -> "down"
        }
        val n = toks.firstOrNull { it.toIntOrNull() != null }?.toIntOrNull() ?: 1
        return Command.Scroll(dir, n.coerceIn(1, 20))
    }

    private fun parseVolume(rest: String): Command? {
        val t = rest.trim().lowercase()
        val n = Regex("\\\\d{1,3}|\\d{1,3}").find(t)?.value?.toIntOrNull()
        return when {
            t.startsWith("up") || t.contains("올려") || t.contains("키워") || t.contains("높") -> Command.Volume("up")
            t.startsWith("down") || t.contains("내려") || t.contains("줄여") || t.contains("낮") -> Command.Volume("down")
            t.contains("mute") || t.contains("음소거") || t == "0" -> Command.Volume("mute", 0)
            n != null -> Command.Volume("set", n.coerceIn(0, 100))
            else -> null
        }
    }

    private fun parseAlarm(rest: String): Command? {
        val nums = Regex("\\d{1,2}").findAll(rest).map { it.value.toInt() }.toList()
        if (nums.isEmpty()) return null
        val h = nums[0].coerceIn(0, 23)
        val m = (nums.getOrNull(1) ?: 0).coerceIn(0, 59)
        return Command.Alarm(h, m)
    }

    private fun parseTimer(rest: String): Command? {
        val t = rest.trim().lowercase()
        if (t.isEmpty()) return null
        val hour = Regex("(\\d{1,2})\\s*시간|(\\d{1,2})h").find(t)
        val min = Regex("(\\d{1,3})\\s*분|(\\d{1,3})m(?!s)").find(t)
        val sec = Regex("(\\d{1,4})\\s*초|(\\d{1,4})s").find(t)
        fun firstNum(m: MatchResult?): Int = m?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.toIntOrNull() ?: 0
        var total = firstNum(hour) * 3600 + firstNum(min) * 60 + firstNum(sec)
        if (total <= 0) total = Regex("\\d{1,5}").find(t)?.value?.toIntOrNull() ?: 0
        if (total !in 1..86400) return null
        return Command.Timer(total)
    }

    private fun parseTorch(rest: String): Command? = when {
        rest.startsWith("on") || rest.contains("켜") -> Command.Torch(true)
        rest.startsWith("off") || rest.contains("꺼") -> Command.Torch(false)
        else -> null
    }

    /** 1.0.85 — 시선 마우스 인라인 명령: "gaze on/off" · "시선마우스 켜/꺼" · "시선 마우스 켜줘" */
    private fun parseGaze(rest: String): Command? = when {
        rest.contains("off") || rest.contains("꺼") || rest.contains("끄") || rest.contains("정지") || rest.contains("중지") -> Command.GazeCursor(false)
        rest.contains("on") || rest.contains("켜") || rest.contains("시작") || rest.contains("실행") -> Command.GazeCursor(true)
        else -> null
    }

    /** 1.0.88 — 공중 손 제스처 인라인 명령: "hand on/off" · "손마우스 켜/꺼" · "공중손 on/off" · "에어마우스 on/off" */
    private fun parseHand(rest: String): Command? = when {
        rest.contains("off") || rest.contains("꺼") || rest.contains("끄") || rest.contains("정지") || rest.contains("중지") -> Command.HandAir(false)
        rest.contains("on") || rest.contains("켜") || rest.contains("시작") || rest.contains("실행") -> Command.HandAir(true)
        else -> null
    }

    private fun parseSearch(rest: String, hasSiteToken: Boolean): Command? {
        val raw = rest.trim()
        if (raw.isEmpty()) return null
        val toks = raw.split(Regex("\\s+"))
        val first = toks[0].lowercase()
        val site = when (first) {
            "유튜브", "youtube", "yt" -> "youtube"
            "구글", "google", "크롬", "chrome" -> "google"
            "네이버", "naver" -> "naver"
            "지도", "maps", "map", "구글맵" -> "maps"
            "플레이스토어", "play", "playstore", "플레이" -> "play"
            else -> null
        }
        if (site != null && toks.size >= 2) {
            return Command.Search(toks.drop(1).joinToString(" ").trim(), site)
        }
        return Command.Search(raw, if (hasSiteToken) "google" else "google")
    }

    private fun parseMedia(head: String, rest: String): Command? {
        val t = (head + " " + rest).trim()
        val action = when {
            t.contains("pause") || t.contains("일시정지") || t.contains("멈춰") || t.contains("정지") -> "pause"
            t.contains("next") || t.contains("다음") -> "next"
            t.contains("prev") || t.contains("이전") || t.contains("앞곡") -> "prev"
            t.contains("play") || t.contains("재생") || t.contains("틀어") -> "play"
            else -> return null
        }
        return Command.Media(action)
    }
}

/**
 * 1.0.80 — 잠금해제·원격 기기 조작 판별 + 원격 연결 안내 (순수 Kotlin · 단위 테스트 대상).
 *  - "휴대폰 잠금해제 해줘" · "태블릿 잠금 열어줘" · "기기 잠금해제" · "화면 열어" · "unlock" 을 잠금해제 요청으로 본다.
 *  - 이런 요청은 웹 검색(SmartThings Find 설명 등)으로 절대 새지 않고 원격/기기 잠금해제 경로로 보낸다.
 */
object LockUnlockCommand {
    /** 원격 대상 기기가 같은 계정에 없거나 인증 전일 때의 안내 (웹 검색 대신 이 문구를 말한다) */
    const val REMOTE_NOT_CONNECTED_GUIDE =
        "원격 제어할 휴대폰이 아직 같은 계정으로 로그인/인증되지 않았어요. 설정 → 계정·동기화에서 두 기기를 연결하고 잠금해제 PIN을 저장해 주세요."

    /** 수신 측에서 PIN 이 저장돼 있지 않을 때 덧붙이는 안내 */
    const val NO_PIN_GUIDE =
        "잠금해제 PIN이 저장돼 있지 않아 화면만 깨웠어요. 잠금이 남아 있으면 설정 → 기기에서 잠금해제 PIN을 저장해 주세요."

    const val UNLOCKED_REPLY = "잠금을 해제했어요."
    const val STILL_LOCKED_REPLY = "잠금을 해제하지 못했어요. 잠금해제 PIN을 확인해 주세요."
    const val SCREEN_ON_REPLY = "화면을 켰어요. 잠금은 걸려 있지 않아요."

    private val appOpenGuard = listOf("설정", "유튜브", "크롬", "카메라", "갤러리", "계정", "앱", "페이지", "사이트", "동기화", "노션", "지메일")

    /** 잠금해제·화면 깨우기 요청인가 */
    fun isUnlockCommand(text: String): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        if (t.contains("잠금해제") || t.contains("잠금 해제") || t.contains("잠금풀") || t.contains("잠금 풀") || t.contains("unlock")) return true
        if (t.contains("화면 열어") || t.contains("화면열어") || t.contains("화면 열기") || t.contains("화면열기")) {
            return appOpenGuard.none { t.contains(it) }
        }
        return false
    }

    /** 잠금해제 요청이면서 특정 기기 종류(휴대폰/태블릿 등)가 붙어 있는가 */
    fun targetsDeviceKind(text: String): String? {
        val t = text.lowercase()
        return when {
            listOf("휴대폰", "핸드폰", "스마트폰", "폰", "phone").any { t.contains(it) } -> "휴대폰"
            listOf("태블릿", "tablet").any { t.contains(it) } -> "태블릿"
            else -> null
        }
    }
}
