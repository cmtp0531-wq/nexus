package com.nexus.agent

import com.nexus.agent.agent.DeviceHandoff
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentGate
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.IntentRouter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.100 — 🤝 채팅 AI ↔ 화면 조작 AI 자동 위임·협동
 *
 *  ① DeviceHandoff.extract — [[RUN_DEVICE: …]] 태그 분리 · 본문 태그 제거 · 변형(대소문자·공백·줄바꿈·대괄호)·여러 태그·끊긴 태그
 *  ② stripStreaming — 스트리밍 중 위임 태그 조각이 말풍선에 비치지 않는다
 *  ③ detectUnfulfilledPromise — 캡처된 실제 빈 약속 문장 5개 모두 true, 질문·완료 보고·설명·잡담 false
 *  ④ buildGoalFromContext — 직전 사용자 요청 + AI 약속을 합친 조작 AI 용 구체적 목표
 *  ⑤ isContinuation / resolveContinuationGoal — "계속"·"어"·"응"·"ㅇㅇ"·"그래"·"진행해"·"해줘" + 직전 파일 정리 문맥 → 구체 목표,
 *     단순 잡담 뒤 "어" → null, 완료 보고 뒤 → null, 질문·"어떻게" → false
 *  ⑥ IntentGate / IntentRouter / FastIntentRouter — 계속 발화를 DEVICE 로 고정
 *  ⑦ AgentEngine 배선 — runChat 위임(태그 → runDevice, 빈 약속 → runDevice), 1회 위임 가드 autoDelegated, startInternal 계속 발화 직결, 시스템 프롬프트 지침
 *  ⑧ 버전 100 / 1.0.100 / README ## NOX 1.0.100
 */
class Version1100Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc(): String = mainSrc("agent/AgentEngine.kt")

    /** 실제 버그 캡처 (2026-12-31 11:16 스크린샷 · NOX 1.0.99) */
    private val capturePromises = listOf(
        "아, 말로만 자꾸 떠들어서 짜증 났겠다. 바로 내 파일 앱 열어서 다운로드 폴더부터 직접 정리할게.",
        "기다리게 해서 미안해, 바로 내 파일 열어서 정리 시작할게.",
        "내부 저장소 스캔해서 카테고리별로 싹 분류하고 이름도 바꿀게.",
        "내 파일 앱 열어서 다운로드 폴더 안의 파일들 지금 바로 분류하고 있어.",
        "정리 끝나는 대로 다시 보고할게.",
    )

    // ─────────── ① extract ───────────

    @Test
    fun extractSplitsRunDeviceTagIntoDisplayTextAndGoal() {
        val r = DeviceHandoff.extract(
            "바로 파일 정리 시작할게. [[RUN_DEVICE: 내부 저장소 파일 목록을 확인하고 카테고리별 폴더로 분류한 뒤 이름도 바꿔서 정리해]]"
        )
        assertTrue(r.hasGoal)
        assertEquals("바로 파일 정리 시작할게.", r.displayText)
        assertEquals("내부 저장소 파일 목록을 확인하고 카테고리별 폴더로 분류한 뒤 이름도 바꿔서 정리해", r.goal)
        assertFalse("태그는 본문에 남지 않는다", r.displayText.contains("RUN_DEVICE"))
        assertFalse(r.displayText.contains("[["))
    }

    @Test
    fun extractToleratesCaseWhitespaceNewlinesBracketsAndMultipleTags() {
        // 대소문자 · 공백 · 콜론 변형
        val lower = DeviceHandoff.extract("설정 열어서 끌게 [[run_device: 설정 앱에서 와이파이 끄기]]")
        assertEquals("설정 열어서 끌게", lower.displayText)
        assertEquals("설정 앱에서 와이파이 끄기", lower.goal)

        // 줄바꿈 · 공백 · 한 겹 대괄호 · 전각 콜론
        val multi = DeviceHandoff.extract("정리할게.\n[ RUN_DEVICE ：\n다운로드 폴더 스캔해서\n카테고리별로 분류\n]")
        assertEquals("정리할게.", multi.displayText)
        assertEquals("다운로드 폴더 스캔해서 카테고리별로 분류", multi.goal)

        // 여러 태그 → " / " 로 연결하고 본문에서는 모두 제거
        val two = DeviceHandoff.extract("둘 다 할게 [[RUN_DEVICE: 파일 목록 보기]] 그리고 [[RUN_DEVICE: 다운로드 정리]]")
        assertEquals("둘 다 할게 그리고", two.displayText)
        assertEquals("파일 목록 보기 / 다운로드 정리", two.goal)

        // 태그만 있고 본문이 없으면 안내 한마디로 대체
        val only = DeviceHandoff.extract("[[RUN_DEVICE: 파일 정리해]]")
        assertTrue(only.hasGoal)
        assertEquals(DeviceHandoff.FALLBACK_DISPLAY, only.displayText)
        assertEquals("파일 정리해", only.goal)

        // 태그가 없으면 그대로 — goal 없음
        val none = DeviceHandoff.extract("안녕! 오늘 뭐 할까?")
        assertFalse(none.hasGoal)
        assertEquals("안녕! 오늘 뭐 할까?", none.displayText)
        assertEquals("", none.goal)

        // 닫히기 전에 끊긴 태그도 본문에서 지운다 (goal 은 없음)
        val cut = DeviceHandoff.extract("정리할게. [[RUN_DEVICE: 다운로드 폴더")
        assertFalse(cut.hasGoal)
        assertEquals("정리할게.", cut.displayText)
        assertEquals("", DeviceHandoff.extract("").goal)
    }

    @Test
    fun stripStreamingHidesCompleteUnclosedAndPartialTag() {
        assertEquals("바로 할게.", DeviceHandoff.stripStreaming("바로 할게. [[RUN_DEVICE: 파일 정리]]"))
        assertEquals("바로 할게.", DeviceHandoff.stripStreaming("바로 할게. [[RUN_DEVICE: 파일 정리"))
        assertEquals("바로 할게.", DeviceHandoff.stripStreaming("바로 할게. [[RUN_DEV"))
        assertEquals("바로 할게.", DeviceHandoff.stripStreaming("바로 할게. [["))
        assertEquals("평소 문장 그대로", DeviceHandoff.stripStreaming("평소 문장 그대로"))
    }

    // ─────────── ② detectUnfulfilledPromise ───────────

    @Test
    fun detectsEveryCapturedEmptyPromise() {
        for (line in capturePromises) {
            assertTrue("빈 약속 감지: $line", DeviceHandoff.detectUnfulfilledPromise(line))
        }
        // 비슷한 다른 착수·진행 약속
        for (line in listOf(
            "바로 설정 열어서 와이파이 끌게.",
            "다운로드 폴더 스캔해서 정리 시작할게.",
            "지금 다운로드 폴더 안의 파일들 분류하고 있어.",
            "음악 앱 열어서 재생할게.",
            "갤러리 열어서 사진 정리하는 중이야.",
            "파일 이름도 바꿔줄게.",
        )) {
            assertTrue("기기·파일 약속: $line", DeviceHandoff.detectUnfulfilledPromise(line))
        }
    }

    @Test
    fun questionsDoneReportsExplanationsAndChatAreNotPromises() {
        for (line in listOf(
            // 질문
            "파일 정리 어떻게 하는 거야?",
            "다운로드 폴더가 뭐야?",
            "유튜브 앱이 뭐야?",
            "파일 정리 방법 알려줘",
            "폴더 정리 앱 추천해줘",
            // 과거 완료 보고
            "다운로드 폴더 정리 다 했어. 파일 12개 옮겼어.",
            "어제 다운로드 폴더 정리했어.",
            "이미 다 정리했어. 파일 12개 옮겼어!",
            "설정에서 와이파이 껐어.",
            // 일반 설명 · 잡담 · 무관한 약속
            "파일 정리는 종류별 폴더로 나누면 돼.",
            "다운로드 폴더는 보통 /sdcard/Download에 있어.",
            "이 앱은 파일 정리 기능이 있어.",
            "안녕! 오늘 뭐 도와줄까?",
            "오늘 기분이 별로야",
            "ㅋㅋㅋ 고마워",
            "내일 시험 공부할게",
            "어제 파일 정리할게라고 했잖아",
        )) {
            assertFalse("약속 아님: $line", DeviceHandoff.detectUnfulfilledPromise(line))
        }
    }

    @Test
    fun hasPromiseAndDoneReportSeparation() {
        assertTrue(DeviceHandoff.hasPromise("이름도 바꿀게."))
        assertTrue(DeviceHandoff.hasPromise("분류하고 있어."))
        assertTrue(DeviceHandoff.hasPromise("정리 시작할게."))
        assertFalse(DeviceHandoff.hasPromise("기다리게 해서 미안해.")) // 부사 "~게" 는 약속이 아니다
        assertFalse(DeviceHandoff.hasPromise("길게 말하지 마.")) // 길게 는 부사 — 약속 어미가 아니다
        assertTrue(DeviceHandoff.isDoneReport("다 정리했어. 파일 12개 옮겼어."))
        assertFalse(DeviceHandoff.isDoneReport("바로 내 파일 앱 열어서 다운로드 폴더부터 직접 정리할게."))
    }

    // ─────────── ③ buildGoalFromContext ───────────

    @Test
    fun buildGoalCombinesOriginalRequestAndPromise() {
        val goal = DeviceHandoff.buildGoalFromContext(
            "계속",
            capturePromises[0],
            listOf(
                "사용자" to "파일정리해줘",
                "녹스" to "아까는 못 했어.",
            ),
        )
        assertTrue(goal.contains("파일정리해줘"))
        assertTrue(goal.contains("다운로드 폴더부터 직접 정리할게"))
        assertTrue(goal.contains(DeviceHandoff.GOAL_SUFFIX))

        // 사용자 메시지 자체가 기기/파일 요청이면 그것을 원래 요청으로 쓴다
        val direct = DeviceHandoff.buildGoalFromContext(
            "핸드폰의 파일들 카테고리별로 묶고 이름도 파일 내용따라 바꿔서 예쁘게 정리해줘",
            capturePromises[2],
            emptyList(),
        )
        assertTrue(direct.contains("핸드폰의 파일들 카테고리별로 묶고 이름도"))
        assertTrue(direct.contains("카테고리별로 싹 분류하고 이름도 바꿀게"))
        assertTrue(direct.contains("지금 이 기기에서 도구"))
        assertEquals("", DeviceHandoff.buildGoalFromContext("", ""))
    }

    // ─────────── ④ isContinuation ───────────

    @Test
    fun isContinuationRecognizesShortContinueAndConfirmUtterances() {
        for (t in listOf(
            "계속", "계속해", "계속해줘", "계속 진행해", "이어서", "진행", "진행해", "진행해줘",
            "어", "응", "ㅇㅇ", "ㅇ", "네", "그래", "그럼", "좋아", "해줘", "해", "시작해",
            "어 계속해", "응 진행해", "그래 계속", "어, 계속 진행해줘", "  계속!  ", "ㅇㅇ.", "빨리 해줘",
        )) {
            assertTrue("계속 발화: $t", DeviceHandoff.isContinuation(t))
        }
        for (t in listOf(
            "어떻게", "어디", "어때", "안녕", "오늘 날씨 어때?", "계속?", "응?", "고마워",
            "오늘 기분이 별로야", "파일정리해줘", "", "   ", "지금 바로 파일 정리 시작해줘",
        )) {
            assertFalse("계속 발화 아님: $t", DeviceHandoff.isContinuation(t))
        }
    }

    // ─────────── ⑤ resolveContinuationGoal ───────────

    @Test
    fun resolvesContinuationToConcreteDeviceGoalFromFileOrganizeContext() {
        val recent = listOf(
            "사용자" to "핸드폰의 파일들 카테고리별로 묶고 이름도 파일 내용따라 바꿔서 예쁘게 정리해줘",
            "녹스" to capturePromises[0],
            "사용자" to "어",
            "녹스" to capturePromises[1],
        )
        for (cont in listOf("계속", "어", "응", "ㅇㅇ", "그래", "진행해", "해줘")) {
            val goal = DeviceHandoff.resolveContinuationGoal(cont, recent)
            assertNotNull("\"$cont\" 는 직전 파일 정리 작업으로 이어야 한다", goal)
            assertTrue(goal!!.contains("파일"))
            assertTrue(goal.contains("정리"))
            assertTrue(goal.contains("다운로드 폴더부터 직접 정리할게") || goal.contains("정리 시작할게"))
            assertTrue(goal.contains(DeviceHandoff.GOAL_SUFFIX))
            assertFalse(goal.contains("RUN_DEVICE"))
        }
        assertTrue(DeviceHandoff.hasPendingDeviceWork(recent))
    }

    @Test
    fun continuationAfterPlainChatIsNullSoItNeverFiresDeviceAiByMistake() {
        val chat = listOf(
            "사용자" to "안녕",
            "녹스" to "안녕! 오늘 뭐 도와줄까?",
            "사용자" to "심심해",
            "녹스" to "그럼 나랑 수수께끼 할래?",
        )
        for (cont in listOf("어", "응", "ㅇㅇ", "계속", "그래", "진행해", "해줘")) {
            assertNull("잡담 뒤 \"$cont\" 은 조작 AI 로 가지 않는다", DeviceHandoff.resolveContinuationGoal(cont, chat))
        }
        assertFalse(DeviceHandoff.hasPendingDeviceWork(chat))
        // 계속 발화가 아니면 기기 작업 문맥이 있어도 null
        val work = listOf("사용자" to "파일정리해줘", "녹스" to capturePromises[0])
        assertNull(DeviceHandoff.resolveContinuationGoal("오늘 날씨 어때?", work))
        assertNull(DeviceHandoff.resolveContinuationGoal("어떻게", work))
    }

    @Test
    fun continuationAfterDoneReportOrWithoutDeviceWorkIsNull() {
        val done = listOf(
            "사용자" to "파일정리해줘",
            "녹스" to "다 정리했어. 파일 12개 옮겼어.",
        )
        assertNull(DeviceHandoff.resolveContinuationGoal("어", done))
        assertNull(DeviceHandoff.resolveContinuationGoal("계속", done))
        assertFalse(DeviceHandoff.hasPendingDeviceWork(done))

        // 약속만 남고 원래 요청이 창 밖으로 밀려도 AI 약속으로 이어 간다
        val promiseOnly = listOf(
            "사용자" to "계속",
            "녹스" to capturePromises[4],
        )
        val g = DeviceHandoff.resolveContinuationGoal("어", promiseOnly)
        assertNotNull(g)
        assertTrue(g!!.contains("정리 끝나는 대로 다시 보고할게"))
        assertTrue(g.contains(DeviceHandoff.GOAL_SUFFIX))
    }

    // ─────────── ⑥ 라우팅 (IntentGate · IntentRouter · FastIntentRouter) ───────────

    @Test
    fun continuationRoutesToDeviceInEveryRouterOnlyWhenPendingWorkExists() {
        for (c in listOf("계속", "어", "응", "ㅇㅇ", "그래", "진행해", "해줘", "어 계속 진행해줘")) {
            assertEquals("대기 작업 있을 때 DEVICE: $c", IntentGate.Gate.DEVICE, IntentGate.decide(c, pendingDeviceWork = true))
        }
        // 대기 작업이 없으면 예전처럼 잡담/대화로 남는다
        assertEquals(IntentGate.Gate.CHAT, IntentGate.decide("계속", pendingDeviceWork = false))
        assertEquals(IntentGate.Gate.CHAT, IntentGate.decide("어", pendingDeviceWork = false))
        assertEquals(IntentGate.Gate.CHAT, IntentGate.decide("응", pendingDeviceWork = false))
        assertEquals(IntentGate.Gate.CHAT, IntentGate.decide("진행해", pendingDeviceWork = false))

        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.CHAT, "계속", pendingDeviceWork = true))
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.SEARCH, "어", pendingDeviceWork = true))
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute("진행해", pendingDeviceWork = true))
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute("응", pendingDeviceWork = true))
        assertEquals(AiRoute.CHAT, IntentRouter.refineRoute(AiRoute.CHAT, "계속", pendingDeviceWork = false))
        assertEquals(AiRoute.CHAT, IntentRouter.fallbackRoute("계속", pendingDeviceWork = false))
        // "어 계속 진행해줘" 는 AI 라우터로 보내면 안 된다 (대기 작업 있을 때)
        assertTrue(IntentRouter.needsAiRouting("어 계속 진행해줘"))
        assertFalse(IntentRouter.needsAiRouting("어 계속 진행해줘", pendingDeviceWork = true))
        assertTrue(IntentRouter.systemPrompt().contains("continuation"))
        assertTrue(IntentRouter.systemPrompt().contains("계속"))

        for (c in listOf("계속", "어", "응", "ㅇㅇ", "그래", "진행해", "해줘")) {
            assertEquals("대기 작업 있을 때 DEVICE: $c", IntentKind.DEVICE, FastIntentRouter.classifyByRules(c, pendingDeviceWork = true))
        }
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules("진행해"))
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules("계속"))
        assertEquals(IntentKind.SMALL_TALK, FastIntentRouter.classifyByRules("어"))
    }

    // ─────────── ⑦ AgentEngine · Prompt 배선 ───────────

    @Test
    fun runChatDelegatesTagOrEmptyPromiseToRunDeviceOncePerTurn() {
        val e = engineSrc()
        // 위임 목표 변수 · 1회 위임 가드
        assertTrue(e.contains("var delegateGoal: String? = null"))
        assertTrue(e.contains("var autoDelegated = false"))
        // ① 명시적 태그 추출 → 본문만 보여 주고 goal 을 위임 목표로
        assertTrue(e.contains("val handoff = DeviceHandoff.extract(finalText)"))
        assertTrue(e.contains("if (handoff.hasGoal) {"))
        assertTrue(e.contains("finalText = handoff.displayText"))
        assertTrue(e.contains("delegateGoal = handoff.goal"))
        // ② 빈 약속 자동 가로채기 → buildGoalFromContext
        assertTrue(e.contains("DeviceHandoff.detectUnfulfilledPromise(finalText)"))
        assertTrue(e.contains("DeviceHandoff.buildGoalFromContext("))
        assertTrue(e.contains("delegateGoal = built"))
        // "안 됩니다" 차단은 오프라인 등 위임할 수 없을 때의 폴백으로만 남는다
        assertTrue(e.contains("finalText = FileChatGuard.CHAT_PATH_MESSAGE"))
        // finishChat 으로 말풍선을 보여 준 뒤 곧바로 조작 AI(runDevice) 를 실제로 실행
        val finishAt = e.indexOf("finishChat(finalText, status, model, startedAt, mood, streamed = replyStreamed, voiceStream = voiceTts)")
        val delegateAt = e.indexOf("val handoffGoal = delegateGoal")
        assertTrue("위임 실행은 finishChat 뒤", finishAt >= 0 && delegateAt > finishAt)
        assertTrue(e.contains("if (handoffGoal != null && !autoDelegated && status == \"done\") {"))
        assertTrue(e.contains("autoDelegated = true"))
        assertTrue(e.contains("runDevice(handoffGoal, conversation, app.settings.maxSteps)"))
        // 대화 경로에 파일 도구가 없어도 실제로 조작 AI 가 실행하므로, 예전처럼 앞에서 잘라 막지 않는다
        val extractAt = e.indexOf("val handoff = DeviceHandoff.extract(finalText)")
        val guardAt = e.indexOf("FileChatGuard.isFileWorkEmptyPromise(goal, finalText)")
        assertTrue(guardAt > extractAt)
    }

    @Test
    fun startInternalSendsContinuationToRunDeviceAndSystemPromptsCarryGuide() {
        val e = engineSrc()
        assertTrue(e.contains("val handoffRecent = priorConversationTurns().takeLast(DeviceHandoff.CONTEXT_WINDOW)"))
        assertTrue(e.contains("val pendingDeviceWork = attachments.isEmpty() && DeviceHandoff.hasPendingDeviceWork(handoffRecent)"))
        assertTrue(e.contains("FastIntentRouter.classifyByRules(goal, pendingDeviceWork)"))
        assertTrue(e.contains("if (IntentGate.decide(goal, pendingDeviceWork) == IntentGate.Gate.DEVICE) fastIntent = IntentKind.DEVICE"))
        assertTrue(e.contains("val gate = IntentGate.decide(goal, pendingDeviceWork)"))
        assertTrue(e.contains("val continuationGoal = DeviceHandoff.resolveContinuationGoal(goal, handoffRecent)"))
        assertTrue(e.contains("job = launchProcessing { runDevice(continuationGoal, conversation, app.settings.maxSteps) }"))

        // 계속 발화 직결은 강제 호출어 분기 뒤, 오프라인·일반 대화(runChat) 분기보다 앞이다
        val afterForced = e.indexOf("if (pendingDeviceWork) {")
        assertTrue(afterForced > e.indexOf("if (forcedCmd.forced) {"))
        assertTrue(afterForced < e.indexOf("// 1.0.41 — 오프라인 채팅 직행"))
        assertTrue(afterForced < e.indexOf("runChat(goal, conversation, attachments)"))

        // runAiRoute 도 계속 발화를 DEVICE 로 고정
        assertTrue(e.contains("IntentRouter.fallbackRoute(goal, pendingWork)"))
        assertTrue(e.contains("IntentRouter.refineRoute(route0, goal, pendingWork)"))

        // 스트리밍 중 태그 제거
        assertTrue(e.contains("DeviceHandoff.stripStreaming(InlineCommandParser.stripTags(raw.toString()))"))

        // 시스템 프롬프트 — chatSystem · quickChatSystem · voiceQuickChatSystem 모두 위임 지침 포함
        assertEquals(3, Regex("DeviceHandoff\\.systemGuide\\(\\)").findAll(e).count())
        val guide = DeviceHandoff.systemGuide()
        assertTrue(guide.contains("[[RUN_DEVICE:"))
        assertTrue(guide.contains("화면 조작 AI"))
        assertTrue(guide.contains("빈 약속"))
        assertTrue(guide.contains("계속"))
        // Prompt.NO_FAKE_ACTION_GUIDE 에도 위임 안내
        assertTrue(Prompt.NO_FAKE_ACTION_GUIDE.contains("[[RUN_DEVICE"))
        assertTrue(Prompt.NO_FAKE_ACTION_GUIDE.contains("화면 조작 AI"))
        assertTrue(mainSrc("agent/Prompt.kt").contains("[[RUN_DEVICE: 구체적인 목표]]"))
    }

    // ─────────── ⑧ 버전 100 · README ───────────

    @Test
    fun versionBumpedTo1100AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(112, code)
        assertTrue(props.contains("versionName=1.0.112"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.100"))
        assertTrue(readme.contains("Version1100Test.kt"))
        for (kw in listOf(
            "DeviceHandoff", "RUN_DEVICE", "detectUnfulfilledPromise", "buildGoalFromContext",
            "resolveContinuationGoal", "isContinuation", "autoDelegated", "stripStreaming", "FALLBACK_DISPLAY",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.100 이 1.0.99 위에 있다", readme.indexOf("## NOX 1.0.100") in 0 until readme.indexOf("## NOX 1.0.99"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1100Test.kt").isFile)
        assertEquals(112, BuildConfig.VERSION_CODE)
        assertEquals("1.0.112", BuildConfig.VERSION_NAME)
    }
}
