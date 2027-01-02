package com.nexus.agent

import com.nexus.agent.agent.AppInfo
import com.nexus.agent.agent.AppMatcher
import com.nexus.agent.agent.DegenerateTextGuard
import com.nexus.agent.agent.DeviceTools
import com.nexus.agent.agent.FastDispatcher
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.TaskQuickAck
import com.nexus.agent.agent.ToolLoopGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.119 — 외계어·프롬프트 누출 차단 + 녹스 앱 인식 수리 + list_apps 앱 탐색 우선순위
 *
 *  사용자 제보(NOX 1.0.117 스크린샷):
 *   - "다라 요청을 복창하고 동은 이 다나 없이 요청을 복창하고 ..." — 빠른 확인이 프롬프트 단어를 삼켜 반복 루프
 *   - "곧 이지 없다는" — 중간에 깨진 미완결 토막
 *   - open_app(name=녹스) 3번 연속 실패 → 플레이스토어 헤맴
 *  추가 지시:
 *   - "앱 목록을 요청하면 쫙줘야지. 그리고 실패가 아니라 플레이스토어에 없으면 당연히 탭에서 찾아야하는거아냐?"
 *   → ① DegenerateTextGuard  ② TaskQuickAck/FastDispatcher 프롬프트 정리 + 퇴화 차단
 *     ③ AppMatcher 녹스/nox/넥서스/nexus → com.nexus.agent · 피클/pickle 토큰 별칭
 *     ④ list_apps 도구 + open_app 실패 시 후보·전체 목록·list_apps 안내 + 홈/앱 서랍 → 플레이스토어 우선순위
 *     ⑤ 1.0.117 이하 불변식 유지
 */
class Version1118Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun uiDir(): File = listOf(
        File("src/main/java/com/nexus/agent/ui"),
        File("../app/src/main/java/com/nexus/agent/ui"),
    ).first { it.isDirectory }
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ─────────── ① AppMatcher — 녹스(NOX) 자기 앱 · 피클 별칭 ───────────

    @Test
    fun appMatcherResolvesSelfAndPickleAliasesFor1118() {
        val apps = listOf(
            AppInfo("NOX", "com.nexus.agent"),
            AppInfo("유튜브", "com.google.android.youtube"),
            AppInfo("YouTube Music", "com.google.android.apps.youtube.music"),
            AppInfo("Pickle", "ai.pickle.assistant"),
            AppInfo("설정", "com.android.settings"),
        )
        // 1.0.117 제보: open_app("녹스") 가 실패하던 문제 — 녹스/nox/넥서스/nexus 모두 자기 자신으로 매칭
        for (q in listOf("녹스", "녹스앱", "녹스 앱", "nox", "NOX", "nox app", "넥서스", "넥서스앱", "nexus", "nexus app", "com.nexus.agent")) {
            assertEquals("'$q' → com.nexus.agent", "com.nexus.agent", AppMatcher.find(q, apps)?.app?.pkg)
            assertNotNull("'$q' strict 매칭", AppMatcher.findStrict(q, apps))
        }
        assertTrue(AppMatcher.isSelfAppName("녹스"))
        assertTrue(AppMatcher.isSelfAppName("녹스앱"))
        assertTrue(AppMatcher.isSelfAppName("NOX"))
        assertTrue(AppMatcher.isSelfAppName("넥서스"))
        assertTrue(AppMatcher.isSelfAppName("nexus"))
        assertTrue(AppMatcher.isSelfAppName("com.nexus.agent"))
        assertTrue(AppMatcher.isSelfAppName("이 앱"))
        assertTrue(AppMatcher.isSelfAppName("현재 앱"))
        assertFalse(AppMatcher.isSelfAppName("유튜브"))
        assertFalse(AppMatcher.isSelfAppName("피클"))
        assertFalse(AppMatcher.isSelfAppName("설정"))

        // 다른 앱이 녹스로 잘못 열리지 않는다
        assertEquals("YouTube Music", AppMatcher.find("유튜브 뮤직", apps)?.app?.label)
        assertEquals("설정", AppMatcher.find("설정", apps)?.app?.label)

        // 피클 — 패키지명을 지어내지 않고 설치된 앱의 라벨/패키지 토큰에서 찾는다
        for (q in listOf("피클", "피클앱", "피클 앱", "pickle", "Pickle", "pickle app")) {
            assertEquals("'$q' → Pickle", "ai.pickle.assistant", AppMatcher.find(q, apps)?.app?.pkg)
            assertNotNull("'$q' strict", AppMatcher.findStrict(q, apps))
        }
        // 라벨이 한글로만 된 앱도 토큰 매칭
        val koreanOnly = listOf(AppInfo("피클", "com.unknown.vendor.app"))
        assertEquals("피클", AppMatcher.find("pickle", koreanOnly)?.app?.label)
        assertEquals("피클", AppMatcher.find("피클", koreanOnly)?.app?.label)
        // 피클 앱이 없으면 억지로 다른 앱을 고르지 않는다
        assertNull(AppMatcher.find("피클", apps.filter { it.pkg != "ai.pickle.assistant" }))

        // 1.0.119 — list_apps 목록 포맷: '앱이름 (패키지명)' · query 필터 · 상한 안내
        val all = AppMatcher.formatInstalledApps(apps)
        assertTrue(all.contains("총 5개"))
        assertTrue(all.contains("- NOX (com.nexus.agent)"))
        assertTrue(all.contains("- Pickle (ai.pickle.assistant)"))
        assertTrue(all.contains("- YouTube Music (com.google.android.apps.youtube.music)"))
        // 정렬: 이름순
        assertTrue(all.indexOf("- NOX (com.nexus.agent)") < all.indexOf("- Pickle (ai.pickle.assistant)"))
        val filtered = AppMatcher.formatInstalledApps(apps, "녹스")
        assertTrue(filtered.contains("'녹스' 검색 결과 (1개 / 전체 5개"))
        assertTrue(filtered.contains("- NOX (com.nexus.agent)"))
        assertFalse(filtered.contains("Pickle"))
        val pickleFiltered = AppMatcher.formatInstalledApps(apps, "pickle")
        assertTrue(pickleFiltered.contains("- Pickle (ai.pickle.assistant)"))
        assertFalse(pickleFiltered.contains("NOX"))
        val none = AppMatcher.formatInstalledApps(apps, "존재하지않는앱")
        assertTrue(none.contains("설치된 앱이 없습니다"))
        assertTrue(none.contains("list_apps"))
        // 상한을 넘으면 생략 안내를 붙인다
        val many = (1..40).map { AppInfo("앱$it", "com.example.app$it") }
        val limited = AppMatcher.formatInstalledApps(many, "", limit = 10)
        assertTrue(limited.contains("총 40개"))
        assertTrue(limited.contains("외 30개는 생략"))
        assertFalse(limited.contains("- 앱40 "))

        // AppMatcher 소스에 자기 패키지 상수
        val am = mainSrc("agent/AppMatcher.kt")
        assertTrue(am.contains("const val SELF_PACKAGE = \"com.nexus.agent\""))
        assertTrue(am.contains("fun isSelfAppName("))
        assertTrue(am.contains("private val fuzzyAliases"))
    }

    // ─────────── ② DegenerateTextGuard — 외계어·프롬프트 누출·반복 루프 ───────────

    @Test
    fun degenerateTextGuardDetectsScreenshotGibberishAndAllowsNormalFor1118() {
        // 스크린샷 07:46 원문
        val shot = "다라 요청을 복창하고 동은 이 다나 없이 요청을 복창하고 말고 다라, 다라 요청을 복창하고 없이 이 요청을 복창하고 " +
            "다라 다라 이 요청을 출지 복창하고 것르 요청을 복창하고 다라 요청을 복창하고 다라 이 요청을"
        assertTrue("스크린샷 외계어 원문", DegenerateTextGuard.isDegenerate(shot))
        assertNull(DegenerateTextGuard.cleanOrNull(shot))
        // 스크린샷 07:48 미완결 토막
        assertTrue("'곧 이지 없다는'", DegenerateTextGuard.isDegenerate("곧 이지 없다는"))

        // 정상 한국어는 통과
        assertFalse(DegenerateTextGuard.isDegenerate("알았어. 바로 확인해 볼게!"))
        assertFalse(DegenerateTextGuard.isDegenerate("응, 잠깐만. 설정 열어줄게."))
        assertFalse(DegenerateTextGuard.isDegenerate("알았어. 3D 씬 만들고 영상 녹화해 줄게."))
        assertFalse(DegenerateTextGuard.isDegenerate("지금 확인해서 바로 알려 줄게. 조금만 기다려 줘."))
        assertFalse(DegenerateTextGuard.isDegenerate("ㅋㅋㅋㅋㅋㅋ"))
        assertEquals("알았어. 바로 확인해 볼게!", DegenerateTextGuard.cleanOrNull("  알았어. 바로 확인해 볼게!  "))
        assertNull(DegenerateTextGuard.cleanOrNull("   "))
        assertNull(DegenerateTextGuard.cleanOrNull(null))

        // 프롬프트 누출 단어들
        for (leak in listOf(
            "복창하지 마라", "아래 [말투·성격] 지침을 반드시 그대로 따라", "2단계 본 답변이 이어짐",
            "글자 수·줄 수·문장 수 제한", "사용자가 방금 보낸 요청: 뭐해", "직전 대화: 안녕",
        )) {
            assertTrue("프롬프트 누출: $leak", DegenerateTextGuard.isDegenerate(leak))
        }

        // 반복 루프(누출 단어 없이도 잡는다)
        assertTrue("같은 어절 3회 연속", DegenerateTextGuard.isDegenerate("다라 다라 다라"))
        assertTrue("2~3어절 n-gram 반복", DegenerateTextGuard.isDegenerate("요청을 처리하고 있어 요청을 처리하고 있어 요청을 처리하고 있어"))
        assertTrue("같은 글자 5회 연속", DegenerateTextGuard.isDegenerate("어어어어어"))
        assertTrue("같은 덩어리 3회 연속", DegenerateTextGuard.isDegenerate("다라다라다라"))
        assertTrue("무작위 자모 나열", DegenerateTextGuard.isDegenerate("ㅁㄴㅇㄹ"))

        // 긴 정상 글은 우연한 반복에 걸리지 않는다
        val longNormal = (1..80).joinToString(" ") { "항목$it" } + " 을 확인했어요."
        assertFalse("긴 정상 목록", DegenerateTextGuard.isDegenerate(longNormal))
        // 멀리 떨어진 '예를 들어' 3회는 정상 글로 허용
        val sparse = "예를 들어 첫 번째 방법은 이렇고요. " + (1..30).joinToString(" ") { "설명$it" } + " 예를 들어 두 번째 방법도 있고요. " +
            (31..60).joinToString(" ") { "내용$it" } + " 예를 들어 세 번째 방법은 이래요."
        assertFalse("멀리 떨어진 반복은 허용", DegenerateTextGuard.isDegenerate(sparse))
        // 상수 계약
        assertTrue(DegenerateTextGuard.RETRY_SYSTEM_NOTE.contains("다시 쓰기"))
        assertTrue(DegenerateTextGuard.RETRY_SYSTEM_NOTE.contains("프롬프트 문구는 절대 출력하지 마라"))
        assertTrue(DegenerateTextGuard.SAFE_FALLBACK_REPLY.isNotBlank())
        assertFalse(DegenerateTextGuard.isDegenerate(DegenerateTextGuard.SAFE_FALLBACK_REPLY))
    }

    // ─────────── ③ TaskQuickAck · FastDispatcher 퇴화 차단 ───────────

    @Test
    fun taskQuickAckBlocksDegenerateAndHasNoLeakWordsFor1118() {
        val sys = TaskQuickAck.buildSystemPrompt("녹스", "편하게 반말로, 말이 적은 츤데레")!!
        // 1.0.119 — 부정 지시·금지어 제거: 작은 모델이 '복창' 등 프롬프트 단어를 삼키지 않게
        assertFalse("buildSystemPrompt 에 '복창' 없음", sys.contains("복창"))
        assertFalse(sys.contains("글자 수·줄 수·문장 수 제한을 두지 마라"))
        assertFalse(sys.contains("제한을 두지 마라"))
        assertFalse(sys.contains("요약하지 마라"))
        assertFalse(sys.contains("반복하거나 무작위로"))
        assertFalse(sys.contains("무작위"))
        // 긍정 지침·예시·기존 안전 규칙 유지
        assertTrue(sys.contains("편하게 반말로, 말이 적은 츤데레"))
        assertTrue(sys.contains("감정·성격에 자연스럽게 먼저 반응"))
        assertTrue(sys.contains("알았어. 3D 씬 만들고 영상 녹화해 줄게."))
        assertTrue(sys.contains("응, 잠깐만. 바로 해 줄게."))
        assertTrue(sys.contains("가벼운 인사"))
        assertTrue(sys.contains("삭제·제거 도구가 없다"))
        assertTrue(sys.contains("끝까지 써라"))
        assertNull(TaskQuickAck.buildSystemPrompt("녹스", ""))

        val user = TaskQuickAck.buildUserPrompt("유튜브에서 이무진 노래 틀어줘")
        assertFalse("buildUserPrompt 에 '복창' 없음", user.contains("복창"))
        assertFalse(user.contains("제한 없이"))
        assertTrue(user.contains("유튜브에서 이무진 노래 틀어줘"))

        // 스크린샷 외계어 → sanitize 차단
        val shot = "다라 요청을 복창하고 동은 이 다나 없이 요청을 복창하고 말고 다라, 다라 요청을 복창하고 없이 이 요청을 복창하고"
        assertNull("외계어 차단", TaskQuickAck.sanitize(shot))
        assertNull("미완결 토막 차단", TaskQuickAck.sanitize("곧 이지 없다는"))
        assertEquals("로컬 모델이면 안전 기본 문구로 대체", TaskQuickAck.LOCAL_SAFE_FALLBACK, TaskQuickAck.sanitize(shot, localSafe = true))
        assertEquals(TaskQuickAck.FALLBACK_ACK, TaskQuickAck.LOCAL_SAFE_FALLBACK)
        // 정상 착수 말은 그대로
        assertEquals("알았어. 바로 확인해 볼게!", TaskQuickAck.sanitize("알았어. 바로 확인해 볼게!"))
        assertEquals("응, 잠깐만. 설정 열어줄게.", TaskQuickAck.sanitize("응, 잠깐만. 설정 열어줄게."))
        assertEquals("알았어. 바로 시작할게.\n\n두 번째 줄도 유지.", TaskQuickAck.sanitize("녹스: 알았어. 바로 시작할게.\n\n두 번째 줄도 유지."))

        // 로컬/온디바이스 모델 판별
        assertTrue(TaskQuickAck.isLocalModel(com.nexus.agent.ai.Providers.LOCAL_ONDEVICE_ID, null))
        assertFalse(TaskQuickAck.isLocalModel("gemini", "https://generativelanguage.googleapis.com"))
        assertFalse(TaskQuickAck.isLocalModel(null, null))

        // FastDispatcher quick_ack 도 같은 가드를 통과한다
        val badAck = "다라 요청을 복창하고 동은 이 다나 없이 요청을 복창하고 말고 다라, 다라 요청을 복창하고"
        val badJson = "{\"route\":\"DEVICE\",\"topic_shifted\":false,\"quick_ack\":\"$badAck\"}"
        val d = FastDispatcher.parse(badJson)
        assertNotNull(d)
        assertEquals("퇴화 quick_ack 은 빈 문자열로 버림", "", d!!.quickAck)
        assertEquals(com.nexus.agent.agent.DispatchRoute.DEVICE, d.route)
        val good = FastDispatcher.parse("{\"route\":\"DEVICE\",\"topic_shifted\":false,\"quick_ack\":\"응, 잠깐만. 설정 열어줄게.\"}")
        assertEquals("응, 잠깐만. 설정 열어줄게.", good!!.quickAck)
        val fs = FastDispatcher.systemPrompt("녹스", "편하게 반말로")
        assertFalse("FastDispatcher 프롬프트에도 '복창' 없음", fs.contains("복창"))
        assertFalse(fs.contains("제한을 두지 마라"))
        assertFalse(fs.contains("무작위"))
        assertTrue(fs.contains("끝까지 써라"))
    }

    // ─────────── ④ Prompt · list_apps · open_app 실패 안내 (앱 탐색 우선순위) ───────────

    @Test
    fun promptAndOpenAppFallbackTeachAppSearchPriorityFor1118() {
        // Prompt.kt — SYSTEM / COMPACT 양쪽에 list_apps 등록 + 앱 찾기 우선순위 규칙
        val sys = Prompt.SYSTEM
        assertTrue("SYSTEM 에 list_apps", sys.contains("list_apps"))
        assertTrue("SYSTEM: 정식 이름 안내", sys.contains("이 앱의 정식 이름은 NOX(한국어 '녹스', 패키지 com.nexus.agent)다"))
        assertTrue("SYSTEM: 플레이스토어 검색 금지", sys.contains("플레이스토어에서 녹스를 검색하지 마라"))
        assertTrue("SYSTEM: 먼저 list_apps", sys.contains("먼저 list_apps"))
        assertTrue("SYSTEM: 홈 화면·앱 서랍", sys.contains("홈 화면·앱 서랍"))
        assertTrue("SYSTEM: 플레이스토어는 마지막 수단", sys.contains("플레이스토어는 기기에 정말 설치되지 않았을 때만 마지막 수단"))
        val compact = Prompt.COMPACT_DEVICE_SYSTEM
        assertTrue("COMPACT 에 list_apps", compact.contains("list_apps"))
        assertTrue("COMPACT: 정식 이름 안내", compact.contains("이 앱의 정식 이름은 NOX"))
        assertTrue("COMPACT: 홈 화면·앱 서랍", compact.contains("앱 서랍"))
        assertTrue("COMPACT: 플레이스토어 마지막 수단", compact.contains("플레이스토어는 정말 설치되지 않았을 때만 마지막 수단"))

        // list_apps 가 knownActions 에 들어 실제 JSON 행동으로 파싱된다
        val parsed = Prompt.parse("""{"reason":"설치된 앱 목록 확인","action":"list_apps","args":{"query":"녹스"}}""")
        assertNotNull("list_apps 파싱", parsed)
        assertEquals("list_apps", parsed!!.name)
        assertEquals("녹스", parsed.args.optString("query"))
        val parsedAll = Prompt.parse("""{"action":"list_apps","args":{}}""")
        assertEquals("list_apps", parsedAll?.name)

        // open_app 실패 안내: 후보 + list_apps 안내 + 홈/앱 서랍 → 플레이스토어 우선순위 (+ 짧은 목록은 전체 첨부)
        val fewApps = listOf(
            AppInfo("NOX", "com.nexus.agent"),
            AppInfo("Pickle", "ai.pickle.assistant"),
            AppInfo("계산기", "com.sec.android.app.popupcalculator"),
        )
        val small = DeviceTools.openAppNotFoundMessage("녹스스토어", fewApps)
        assertTrue(small.contains("'녹스스토어' 앱을 찾지 못했습니다"))
        assertTrue("list_apps 안내", small.contains("list_apps"))
        assertTrue("홈·앱 서랍 안내", small.contains("홈 화면·앱 서랍"))
        assertTrue("플레이스토어는 마지막 수단", small.contains("플레이스토어는 기기에 정말 설치되지 않았을 때만 마지막 수단"))
        assertTrue("녹스=NOX · 피클=Pickle 안내", small.contains("녹스=NOX(com.nexus.agent), 피클=Pickle"))
        assertTrue("짧은 목록은 전체 목록을 바로 첨부", small.contains("설치된 앱 전체 목록 (3개)"))
        assertTrue(small.contains("- NOX (com.nexus.agent)"))
        assertTrue(small.contains("- Pickle (ai.pickle.assistant)"))

        val manyApps = (1..40).map { AppInfo("앱$it", "com.example.app$it") } + AppInfo("NOX", "com.nexus.agent")
        val big = DeviceTools.openAppNotFoundMessage("없는앱", manyApps)
        assertTrue(big.contains("list_apps"))
        assertTrue("긴 목록은 list_apps 로 확인 안내", big.contains("list_apps{query=\"이름\"}"))
        assertFalse("긴 목록은 전체를 붙이지 않는다", big.contains("설치된 앱 전체 목록 ("))

        // AgentEngine · DeviceTools 배선
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("DeviceTools.listApps(ctx, strArg(\"query\", \"q\", \"name\", \"filter\", \"keyword\"))"))
        assertTrue(e.contains("\"list_apps\" -> {"))
        assertTrue(e.contains("\"list_apps\" -> \"apps|\""))
        assertTrue(e.contains("DegenerateTextGuard.isDegenerate(preClean)"))
        assertTrue(e.contains("DegenerateTextGuard.RETRY_SYSTEM_NOTE"))
        assertTrue(e.contains("reply = reply.copy(text = DegenerateTextGuard.SAFE_FALLBACK_REPLY)"))
        assertTrue(e.contains("TaskQuickAck.isLocalModel(it.providerId, app.catalog.provider(it.providerId)?.baseUrl)"))
        assertTrue(e.contains("DegenerateTextGuard.isDegenerate(rawDisplaySafe)"))
        val dt = mainSrc("agent/DeviceTools.kt")
        assertTrue(dt.contains("fun listApps(ctx: Context, query: String = \"\"): Pair<Boolean, String>"))
        assertTrue(dt.contains("fun openAppNotFoundMessage(name: String, apps: List<AppInfo>): String"))
        assertTrue(dt.contains("AppMatcher.isSelfAppName(name)"))
        assertTrue(dt.contains("이미 NOX 앱 화면에 있습니다."))
        val p = mainSrc("agent/Prompt.kt")
        assertTrue(p.contains("\"list_apps\", \"advance_step\"") || p.contains("\"open_app\", \"list_apps\""))
        assertTrue(p.contains("list_apps{\\\"query\\\"}"))
        val t = mainSrc("agent/TaskProgressUi.kt")
        assertTrue(t.contains("\"list_apps\" ->"))

        // ToolLoopGuard — 반복/실패 자동 중단 시 다음 행동 1줄 안내
        val openSig = ToolLoopGuard.signature("open_app", org.json.JSONObject().put("name", "녹스"))
        val hint = ToolLoopGuard.nextStepHint(openSig, "'녹스' 앱을 찾지 못했습니다")
        assertTrue(hint.contains("다음 행동:"))
        assertTrue(hint.contains("플레이스토어에서 검색하지 말고"))
        assertTrue(hint.contains("녹스=NOX · 피클=Pickle"))
        assertTrue(ToolLoopGuard.failureStopSummary(openSig, 3, "'녹스' 앱을 찾지 못했습니다").contains("다음 행동:"))
        assertTrue(ToolLoopGuard.stopSummary(openSig, 4).contains("다음 행동:"))
        val otherSig = ToolLoopGuard.signature("list_files", org.json.JSONObject().put("folder", "Download"))
        assertTrue(ToolLoopGuard.stopSummary(otherSig, 4).contains("같은 도구를 다시 부르지 말고"))
    }

    // ─────────── ⑤ 1.0.117 이하 불변식 + 버전·README ───────────

    @Test
    fun previousInvariantsAndLauncherIconsPreservedFor1118() {
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-hdpi/ic_launcher_round.png" to "eeb0342d18ac48a73b730e02db5cb9f5c1549545698ea6c144fc41cd5377e4f4",
            "mipmap-mdpi/ic_launcher.png" to "c33f4f641aca19853ba1b54b432e7d95f70d018a3dfd82a4fd9a6de3db494035",
            "mipmap-mdpi/ic_launcher_round.png" to "e0dc29f7eda0b2f7f8f8645e733b6adf115a28a26a6627fc18de1e3091a2074e",
            "mipmap-xhdpi/ic_launcher.png" to "cbdce5579df7758bbbf86c9ec04253fea5e7dfdf4932822af9442dfb5bde17d8",
            "mipmap-xhdpi/ic_launcher_round.png" to "739bfd630a8dc34356248050a46f5c9bb43ebfe8fb8192e30ef54cdc96a2349f",
            "mipmap-xxhdpi/ic_launcher.png" to "0279e3d736337e88711a492588d6672b206fd4ecbf9dd4b67dfedef5e8b2b373",
            "mipmap-xxhdpi/ic_launcher_round.png" to "072c9903b166be323eb3fd61eca0066edce570ae50e18440929d747b25364729",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
            "mipmap-xxxhdpi/ic_launcher_round.png" to "d80c07a61e58a683cc4848fdfd786940d6762a26e962b43e6db6b60e06a8efa0",
            "drawable/ic_launcher_background.xml" to "57260a08604e51736c843e6b5d6bda65728695d4e048140776ab51c9895a0aaf",
            "drawable/ic_launcher_foreground.xml" to "6f4b921fdd4687217390496f7734ad4e4863c2bbcc184d2468f0f6cc83fbdf2f",
            "drawable/ic_launcher_monochrome.xml" to "fb4b1821fe9cdeb0270cfae0d94df1c11937d2482a1fc7855736c9bc6dab56d9",
        )
        for ((rel, hash) in expected) {
            assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))
        }

        // 1.0.117 4층 뇌 구조 · 1.0.116 단일 유리 코드 · 1.0.115/1.0.114 불변식 유지
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val phaseGate = PhaseGate(checklist, ignoreGuard = ignoreLoopGuard)"))
        assertTrue(e.contains("val fast = FastActVerify.verify(svc.screenJournal, actionStartMs, action.name)"))
        assertTrue(e.contains("val checklist = planChecklist(goal)"))
        assertTrue(e.contains("val notes = AgentNotes()"))
        val glass = mainSrc("ui/LiquidGlass.kt")
        assertTrue(glass.contains("fun Modifier.noxGlassSurface("))
        assertEquals(12f, com.nexus.agent.ui.LiquidGlassTokens.REFRACTION_BLUR_DP, 0.0001f)
        assertTrue(e.contains("val ignoreLoopGuard = app.settings.ignoreToolLoopGuard"))
        assertTrue(e.contains("writingBox = true"))
        assertTrue(mainSrc("agent/FastDispatcher.kt").contains("topic_shifted"))
        assertEquals(1.6f, com.nexus.agent.ui.GLYPH_DEFAULT_WEIGHT, 0.0001f)
        assertEquals(200, com.nexus.agent.agent.ScreenEventJournal.MAX_EVENTS)
        assertEquals(3_000L, TaskQuickAck.TIMEOUT_MS)
        assertEquals(512, TaskQuickAck.MAX_TOKENS)

        // UI 이모티콘 0개 규칙 유지 (허용된 데이터 2줄: 리액션 피커 · 체크박스 파서)
        val violations = mutableListOf<String>()
        var allowed = 0
        fun isEmoji(cp: Int): Boolean =
            cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp == 0xFE0F || cp == 0x20E3
        for (f in uiDir().listFiles { it -> it.extension == "kt" }?.sortedBy { it.name } ?: emptyList()) {
            f.readLines().forEachIndexed { idx, line ->
                var i = 0
                var hit = false
                while (i < line.length) {
                    val cp = line.codePointAt(i)
                    if (isEmoji(cp)) { hit = true; break }
                    i += Character.charCount(cp)
                }
                if (hit) {
                    val allowedLine = line.contains("REACTION_EMOJIS") || line.contains("STEP_PREFIX")
                    if (allowedLine) allowed++ else violations += "${f.name}:${idx + 1}: $line"
                }
            }
        }
        assertTrue("UI 아이콘용 이모티콘 0개 (남은 것: $violations)", violations.isEmpty())
        assertEquals("허용된 데이터 줄은 리액션 피커·체크박스 파서 2줄뿐", 2, allowed)
    }

    @Test
    fun versionBumpedTo1118AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(125, code)
        assertTrue(props.contains("versionName=1.0.125"))
        assertEquals(125, BuildConfig.VERSION_CODE)
        assertEquals("1.0.125", BuildConfig.VERSION_NAME)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.119"))
        assertTrue("1.0.119 이 1.0.117 위에 있다", readme.indexOf("## NOX 1.0.119") in 0 until readme.indexOf("## NOX 1.0.117"))
        assertTrue(readme.contains("Version1118Test.kt"))
        for (kw in listOf("DegenerateTextGuard", "AppMatcher", "list_apps", "프롬프트 누출", "녹스", "피클", "open_app")) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        for (v in listOf("## NOX 1.0.117", "## NOX 1.0.116", "## NOX 1.0.115", "## NOX 1.0.114")) {
            assertTrue("기존 버전 섹션 유지: $v", readme.contains(v))
        }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1118Test.kt").isFile || File("src/test/java/com/nexus/agent/Version1118Test.kt").isFile)
    }
}
