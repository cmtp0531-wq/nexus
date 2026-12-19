package com.nexus.agent.agent

import java.util.Locale

/** 실행 가능한 앱 하나 (이름 + 패키지) */
data class AppInfo(val label: String, val pkg: String)

/**
 * 앱 이름 → 실제 앱 매칭기.
 *
 * 예전에는 부분 포함(maxBy 길이)만 봐서 "유튜브 뮤직"이 "YouTube"로 열리거나
 * "카카오맵"이 "카카오톡"으로 열리는 식의 엉뚱한 앱 선택이 생겼다.
 * 여기서는 점수제로 엄격하게 고른다:
 *   정확 일치(1000) > 별칭(900) > 접두사 일치(700대) > 공백 제거 포함 일치(500대) > 단어 경계 일치(400대)
 * 같은 점수면 이름이 더 짧은 앱, 그다음 이름 순으로 안정적으로 고른다.
 */
object AppMatcher {

    private val rawAliases: Map<String, List<String>> = mapOf(
        // 영상·음악
        "유튜브" to listOf("com.google.android.youtube"),
        "youtube" to listOf("com.google.android.youtube"),
        "유튜브 뮤직" to listOf("com.google.android.apps.youtube.music"),
        "유튜브뮤직" to listOf("com.google.android.apps.youtube.music"),
        "youtube music" to listOf("com.google.android.apps.youtube.music"),
        "넷플릭스" to listOf("com.netflix.mediaclient"),
        "netflix" to listOf("com.netflix.mediaclient"),
        "스포티파이" to listOf("com.spotify.music"),
        "spotify" to listOf("com.spotify.music"),
        "멜론" to listOf("com.iloen.melon"),
        "지니뮤직" to listOf("com.ktmusic.geniemusic"),
        "지니" to listOf("com.ktmusic.geniemusic"),
        "벅스" to listOf("com.neowiz.android.bugs"),
        "티빙" to listOf("com.cjcast.tving.member"),
        "웨이브" to listOf("com.wavve.live"),
        "쿠팡플레이" to listOf("com.coupang.mobile.play"),
        // SNS·메신저
        "인스타그램" to listOf("com.instagram.android"),
        "인스타" to listOf("com.instagram.android"),
        "instagram" to listOf("com.instagram.android"),
        "틱톡" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "디스코드" to listOf("com.discord"),
        "discord" to listOf("com.discord"),
        "텔레그램" to listOf("org.telegram.messenger"),
        "telegram" to listOf("org.telegram.messenger"),
        "페이스북" to listOf("com.facebook.katana"),
        "facebook" to listOf("com.facebook.katana"),
        "엑스" to listOf("com.twitter.android", "com.x.android"),
        "트위터" to listOf("com.twitter.android", "com.x.android"),
        "twitter" to listOf("com.twitter.android", "com.x.android"),
        "카카오톡" to listOf("com.kakao.talk"),
        "카톡" to listOf("com.kakao.talk"),
        "kakaotalk" to listOf("com.kakao.talk"),
        "카카오 스토리" to listOf("com.kakao.story"),
        "라인" to listOf("jp.naver.line.android"),
        "line" to listOf("jp.naver.line.android"),
        "밴드" to listOf("com.nhn.android.band"),
        // 네이버·카카오·포털·지도·교통
        "네이버" to listOf("com.nhn.android.search"),
        "naver" to listOf("com.nhn.android.search"),
        "네이버 지도" to listOf("com.nhn.android.nmap"),
        "네이버지도" to listOf("com.nhn.android.nmap"),
        "naver map" to listOf("com.nhn.android.nmap"),
        "카카오맵" to listOf("net.daum.android.map"),
        "카카오 맵" to listOf("net.daum.android.map"),
        "다음지도" to listOf("net.daum.android.map"),
        "kakaomap" to listOf("net.daum.android.map"),
        "지도" to listOf("com.google.android.apps.maps", "net.daum.android.map", "com.nhn.android.nmap"),
        "maps" to listOf("com.google.android.apps.maps"),
        "구글지도" to listOf("com.google.android.apps.maps"),
        "구글 지도" to listOf("com.google.android.apps.maps"),
        "티맵" to listOf("com.skt.tmap.ku"),
        "tmap" to listOf("com.skt.tmap.ku"),
        "카카오내비" to listOf("com.locnall.KimGiSa"),
        "카카오 네비" to listOf("com.locnall.KimGiSa"),
        "카카오T" to listOf("com.kakao.taxi"),
        "카카오택시" to listOf("com.kakao.taxi"),
        "네이버 웹툰" to listOf("com.naver.linewebtoon"),
        "웹툰" to listOf("com.naver.linewebtoon"),
        "네이버 메일" to listOf("com.nhn.android.mail"),
        "네이버 카페" to listOf("com.nhn.android.band", "com.nhn.android.cafe"),
        // 쇼핑·생활
        "배달의민족" to listOf("com.baemin.bamin", "com.baemin.baemin", "com.baedal.baemin"),
        "배민" to listOf("com.baemin.bamin", "com.baemin.baemin", "com.baedal.baemin"),
        "baemin" to listOf("com.baemin.bamin", "com.baemin.baemin", "com.baedal.baemin"),
        "쿠팡" to listOf("com.coupang.mobile"),
        "coupang" to listOf("com.coupang.mobile"),
        "당근" to listOf("com.towneers.www"),
        "당근마켓" to listOf("com.towneers.www"),
        "karrot" to listOf("com.towneers.www"),
        "토스" to listOf("viva.republica.toss"),
        "toss" to listOf("viva.republica.toss"),
        "카카오페이" to listOf("com.kakao.friends.pay"),
        "네이버페이" to listOf("com.naverfin.paynow"),
        "야놀자" to listOf("com.yanolja.yapp"),
        "여기어때" to listOf("com.goodchoice.android.ohgoodstore"),
        "오늘의집" to listOf("com.bucketplace"),
        "무신사" to listOf("com.musinsa.store"),
        "알바몬" to listOf("com.albamon.app"),
        "알바천국" to listOf("com.alba.android"),
        // 브라우저·파일·기본 앱
        "인터넷" to listOf("com.sec.android.app.sbrowser", "com.android.chrome"),
        "브라우저" to listOf("com.sec.android.app.sbrowser", "com.android.chrome"),
        "삼성인터넷" to listOf("com.sec.android.app.sbrowser"),
        "삼성 인터넷" to listOf("com.sec.android.app.sbrowser"),
        "samsung internet" to listOf("com.sec.android.app.sbrowser"),
        "크롬" to listOf("com.android.chrome"),
        "chrome" to listOf("com.android.chrome"),
        "파이어폭스" to listOf("org.mozilla.firefox"),
        "엣지" to listOf("com.microsoft.emmx"),
        "파일" to listOf("com.sec.android.app.myfiles", "com.google.android.documentsui"),
        "내 파일" to listOf("com.sec.android.app.myfiles"),
        "내파일" to listOf("com.sec.android.app.myfiles"),
        "파일관리자" to listOf("com.sec.android.app.myfiles", "com.google.android.documentsui"),
        "설정" to listOf("com.android.settings"),
        "settings" to listOf("com.android.settings"),
        "카메라" to listOf("com.sec.android.app.camera", "com.google.android.GoogleCamera"),
        "camera" to listOf("com.sec.android.app.camera"),
        "갤러리" to listOf("com.sec.android.gallery3d", "com.google.android.apps.photos"),
        "gallery" to listOf("com.sec.android.gallery3d"),
        "사진" to listOf("com.sec.android.gallery3d", "com.google.android.apps.photos"),
        "포토" to listOf("com.google.android.apps.photos"),
        "플레이스토어" to listOf("com.android.vending"),
        "플레이 스토어" to listOf("com.android.vending"),
        "play store" to listOf("com.android.vending"),
        "갤럭시 스토어" to listOf("com.sec.android.app.samsungapps"),
        "갤럭시스토어" to listOf("com.sec.android.app.samsungapps"),
        "시계" to listOf("com.sec.android.app.clockpackage", "com.google.android.deskclock"),
        "clock" to listOf("com.sec.android.app.clockpackage"),
        "알람" to listOf("com.sec.android.app.clockpackage", "com.google.android.deskclock"),
        "계산기" to listOf("com.sec.android.app.popupcalculator", "com.google.android.calculator"),
        "calculator" to listOf("com.sec.android.app.popupcalculator"),
        "캘린더" to listOf("com.samsung.android.calendar", "com.google.android.calendar"),
        "일정" to listOf("com.samsung.android.calendar", "com.google.android.calendar"),
        "달력" to listOf("com.samsung.android.calendar", "com.google.android.calendar"),
        "calendar" to listOf("com.samsung.android.calendar", "com.google.android.calendar"),
        "노트" to listOf("com.samsung.android.app.notes", "com.google.android.keep"),
        "메모" to listOf("com.samsung.android.app.notes", "com.google.android.keep"),
        "삼성노트" to listOf("com.samsung.android.app.notes"),
        "삼성 노트" to listOf("com.samsung.android.app.notes"),
        "samsung notes" to listOf("com.samsung.android.app.notes"),
        "삼성 메모" to listOf("com.samsung.android.app.notes"),
        "킵" to listOf("com.google.android.keep"),
        "전화" to listOf("com.samsung.android.dialer", "com.google.android.dialer", "com.android.dialer"),
        "phone" to listOf("com.samsung.android.dialer", "com.google.android.dialer"),
        "연락처" to listOf("com.samsung.android.app.contacts", "com.google.android.contacts"),
        "주소록" to listOf("com.samsung.android.app.contacts", "com.google.android.contacts"),
        "contacts" to listOf("com.samsung.android.app.contacts"),
        "메시지" to listOf("com.samsung.android.messaging", "com.google.android.apps.messaging"),
        "문자" to listOf("com.samsung.android.messaging", "com.google.android.apps.messaging"),
        "messages" to listOf("com.samsung.android.messaging", "com.google.android.apps.messaging"),
        // 구글·문서
        "지메일" to listOf("com.google.android.gm"),
        "gmail" to listOf("com.google.android.gm"),
        "메일" to listOf("com.google.android.gm", "com.samsung.android.email.provider"),
        "구글문서" to listOf("com.google.android.apps.docs.editors.docs"),
        "구글 문서" to listOf("com.google.android.apps.docs.editors.docs"),
        "google docs" to listOf("com.google.android.apps.docs.editors.docs"),
        "문서" to listOf("com.google.android.apps.docs.editors.docs", "com.hancom.office.editor.hidden", "com.microsoft.office.officehubrow"),
        "구글 스프레드시트" to listOf("com.google.android.apps.docs.editors.sheets"),
        "스프레드시트" to listOf("com.google.android.apps.docs.editors.sheets"),
        "구글 슬라이드" to listOf("com.google.android.apps.docs.editors.slides"),
        "드라이브" to listOf("com.google.android.apps.docs"),
        "구글드라이브" to listOf("com.google.android.apps.docs"),
        "구글 드라이브" to listOf("com.google.android.apps.docs"),
        "google drive" to listOf("com.google.android.apps.docs"),
        "구글캘린더" to listOf("com.google.android.calendar"),
        "구글 캘린더" to listOf("com.google.android.calendar"),
        "구글 포토" to listOf("com.google.android.apps.photos"),
        "유튜브 키즈" to listOf("com.google.android.apps.youtube.kids"),
        "한컴오피스" to listOf("com.hancom.office.editor.hidden"),
        "한컴 오피스" to listOf("com.hancom.office.editor.hidden"),
        "워드" to listOf("com.microsoft.office.word"),
        "엑셀" to listOf("com.microsoft.office.excel"),
        "파워포인트" to listOf("com.microsoft.office.powerpoint"),
        "원노트" to listOf("com.microsoft.office.onenote"),
        "팀즈" to listOf("com.microsoft.teams"),
        "줌" to listOf("us.zoom.videomeetings"),
        "캔바" to listOf("com.canva.editor"),
        "canva" to listOf("com.canva.editor"),
        "클래스룸" to listOf("com.google.android.apps.classroom"),
        "번역" to listOf("com.google.android.apps.translate"),
        "구글 번역" to listOf("com.google.android.apps.translate"),
        "렌즈" to listOf("com.google.ar.lens"),
        "클로드" to listOf("com.anthropic.claude"),
        "claude" to listOf("com.anthropic.claude"),
        "챗지피티" to listOf("com.openai.chatgpt"),
        "chatgpt" to listOf("com.openai.chatgpt"),
        "제미나이" to listOf("com.google.android.apps.bard"),
        "gemini" to listOf("com.google.android.apps.bard"),
    )

    /** 정규화: 소문자 + 공백/구분자 제거 */
    fun norm(s: String): String = s.lowercase(Locale.ROOT).replace(Regex("[\\s_\\-·.]+"), "")

    private fun tokenize(s: String): List<String> =
        s.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotBlank() }

    val aliases: Map<String, List<String>> = rawAliases.entries.associate { (k, v) -> norm(k) to v }

    data class Match(val app: AppInfo, val score: Int, val via: String)

    /** 이름 하나와 앱 하나의 점수. 맞지 않으면 null. */
    fun scoreMatch(queryRaw: String, app: AppInfo): Match? {
        val raw = queryRaw.trim()
        if (raw.isEmpty()) return null
        val q = norm(raw)
        if (q.isEmpty()) return null
        val labelNorm = norm(app.label)
        val pkgLower = app.pkg.lowercase(Locale.ROOT)

        // 1) 패키지 이름을 정확히 입력한 경우
        if (pkgLower == raw.lowercase(Locale.ROOT)) return Match(app, 990, "패키지")

        // 2) 앱 이름 정확 일치 (공백·대소문자 무시)
        if (labelNorm == q) return Match(app, 1000, "정확 일치")

        // 3) 별칭 정확 일치 (예: 카톡 → 카카오톡, 유튜브 뮤직 → YouTube Music)
        aliases[q]?.let { pkgs ->
            val idx = pkgs.indexOfFirst { it.equals(app.pkg, ignoreCase = true) }
            if (idx >= 0) return Match(app, 900 - idx * 5, "별칭")
        }

        if (q.length < 2) return null

        // 4) 접두사 일치 (앱 이름이 검색어로 시작)
        if (labelNorm.startsWith(q)) {
            return Match(app, 760 - (labelNorm.length - q.length).coerceAtMost(80), "접두사")
        }

        // 5) 공백·구분자를 뺀 포함 일치 (검색어가 앱 이름 안에 있음)
        if (labelNorm.contains(q)) {
            return Match(app, 620 - (labelNorm.length - q.length).coerceAtMost(90), "포함")
        }

        // 6) 단어 경계 일치 (영문 앱 이름의 단어 단위)
        val lTokens = tokenize(app.label)
        val qTokens = tokenize(raw)
        if (lTokens.isNotEmpty() && qTokens.isNotEmpty() && qTokens.all { t -> lTokens.any { it == t } }) {
            return Match(app, 460 - (lTokens.size - qTokens.size).coerceAtMost(60), "단어 경계")
        }

        // 7) 검색어가 앱 이름보다 긴 경우(예: "유튜브 앱") — 아주 보수적으로만
        if (q.startsWith(labelNorm) && labelNorm.length >= 2) {
            return Match(app, 380 - (q.length - labelNorm.length).coerceAtMost(40), "긴 이름 포함")
        }

        // 8) 영문 패키지 일부 일치 — 최후의 수단
        if (q.length >= 4 && q.all { it.code < 128 } && pkgLower.contains(q)) {
            return Match(app, 220, "패키지 부분")
        }
        return null
    }

    /** 가장 잘 맞는 앱 하나. */
    fun find(query: String, apps: List<AppInfo>): Match? {
        if (query.isBlank() || apps.isEmpty()) return null
        return apps.mapNotNull { app -> scoreMatch(query, app) }
            .sortedWith(
                compareByDescending<Match> { it.score }
                    .thenBy { norm(it.app.label).length }
                    .thenBy { it.app.label.lowercase(Locale.ROOT) }
            )
            .firstOrNull()
    }

    /**
     * 빠른 처리용: 확실히 맞을 때만 돌려준다 (애매하면 null → AI 루프에 맡김).
     * 정확 일치·별칭·패키지·접두사만 인정한다 (약한 포함/단어 일치는 제외).
     */
    fun findStrict(query: String, apps: List<AppInfo>): AppInfo? {
        val m = find(query, apps) ?: return null
        return m.app.takeIf { m.score >= 700 }
    }

    /** 비슷한 앱 이름 제안 (못 찾았을 때 안내용) */
    fun suggestions(query: String, apps: List<AppInfo>, limit: Int = 8): List<String> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val tokens = tokenize(query)
        return apps.filter { a ->
            val l = norm(a.label)
            val aliasHit = aliases.any { (k, pkgs) ->
                a.pkg in pkgs && (k.contains(q) || q.contains(k))
            }
            aliasHit ||
                l.any { ch -> q.contains(ch) } ||
                tokens.any { t -> t.length >= 2 && l.contains(t) } ||
                l.take(1) == q.take(1)
        }.map { it.label }.distinct().take(limit)
    }
}
