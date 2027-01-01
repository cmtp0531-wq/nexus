package com.nexus.agent

import androidx.compose.ui.graphics.Color
import com.nexus.agent.agent.EmptyPromiseGuard
import com.nexus.agent.agent.SessionIsolation
import com.nexus.agent.data.MemoryScope
import com.nexus.agent.ui.LiquidGlassTokens
import com.nexus.agent.ui.composerBeamColors
import com.nexus.agent.ui.LiquidGlassDark
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.107 — 🔒 채팅방 완전 격리 · 전 모델 빈 약속 차단 · composerBeam 테두리 고정
 *
 *  ① SessionIsolation — 기본 crossChatMemory=false · 일반 발화("어"/"응"/"안녕"/"기아") 전역 기억 주입 false ·
 *     명시적 요청("다른 채팅에서 말한 거"/"지난번에 기억해둔")만 true · crossChatMemory=true → memoryScope 따름
 *  ② AgentEngine — memorySuffix/memoryBlock/runDevice/scheduleMemoryExtract/ProactiveChat 모두 SessionIsolation 게이트,
 *     무조건 전역 app.memory 를 붙이는 경로 0개 · 로컬 문맥 강화 · 단일 네트워크 판정(refreshOnline)
 *  ③ EmptyPromiseGuard — 도구 미실행 빈 실행 약속 탐지·차단(로컬 Gemma 환각 문장 포함) · 실제 실행/질문/설명은 통과
 *  ④ composerBeam — outline 을 rotate 로 감싸는 코드 완전 부재 + SweepGradient Shader localMatrix(setRotate) 회전 + clipPath
 *  ⑤ 1.0.106 무채색 초투명 물방울·ScreenDewDrops·TopBar 해체 계약 보존
 *  ⑥ 버전 107 / 1.0.107 / README 최상단 ## NOX 1.0.107
 */
class Version1107Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① SessionIsolation 정책 ───────────

    @Test
    fun sessionIsolationDefaultsToStrictPerRoomIsolation() {
        assertFalse(SessionIsolation.DEFAULT_CROSS_CHAT_MEMORY)
        // Settings 기본값도 false — 격리가 기본
        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var crossChatMemory: Boolean"))
        assertTrue(settings.contains("DEFAULT_CROSS_CHAT_MEMORY"))
        assertTrue(settings.contains("putBoolean(\"cross_chat_memory\""))
        // 채팅방 간 기억 공유 토글 문구 (SettingsHub/OtherScreens 연결)
        val screens = mainSrc("ui/OtherScreens.kt")
        assertTrue(screens.contains("채팅방 간 기억 공유"))
        assertTrue(screens.contains("끄면 각 채팅방이 자기 대화만 기억해요. '아까 다른 채팅에서'·'지난번에'처럼 직접 찾을 때만 참고해요."))
        assertTrue(screens.contains("Switch(checked = app.settings.crossChatMemory"))
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("방 격리") && hub.contains("방 공유"))
        // CloudExtras 동기화 반영
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val crossChatMemory: Boolean = false"))
        assertTrue(cloud.contains(".put(\"crossChatMemory\", crossChatMemory)"))
        assertTrue(cloud.contains("o.optBoolean(\"crossChatMemory\", false)"))
        val sync = mainSrc("sync/FirebaseSync.kt")
        assertTrue(sync.contains("crossChatMemory = app.settings.crossChatMemory"))
    }

    @Test
    fun shortOrdinaryRepliesNeverInjectGlobalMemoryWhenIsolated() {
        // 기본값 false = 채팅방 완전 격리
        for (q in listOf("어", "응", "안녕", "계속", "기아", "ㅇㅇ", "그래", "뭐해", "네", "어?", "")) {
            assertFalse("'$q' 는 전역 기억 주입 금지", SessionIsolation.shouldInjectGlobalMemory(q, false))
            assertFalse("'$q' 는 명시 cue 없음", SessionIsolation.hasExplicitMemoryCue(q))
        }
        // 인자 없는 격리 판정도 false
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("", false))
        // OFF 는 공유를 켜도 늘 false
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("내 정보 보여줘", false, MemoryScope.OFF))
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("다른 채팅에서 말한 거", true, MemoryScope.OFF))
    }

    @Test
    fun explicitCrossChatOrMemoryLookupTurnsInjectionOn() {
        for (q in listOf(
            "다른 채팅에서 말한 거 뭐였어?",
            "다른 채팅 얘기 좀 해봐",
            "다른 방에서 나랑 얘기한 거 있어?",
            "지난번에 기억해둔 거 알려줘",
            "기억나? 내가 그거 좋아한다고",
            "저장한 기억 보여줘",
            "저번 채팅에서 정한 거 뭐였지",
            "예전 대화 내용 찾아줘",
            "내 정보 좀 보여줘",
            "내 취향 기억하고 있어?",
            "내 계정 정보 알려줘",
            "내가 좋아하는 거 뭐였는지 기억해?",
        )) {
            assertTrue("'$q' 는 명시적 요청으로 true", SessionIsolation.shouldInjectGlobalMemory(q, false))
        }
    }

    @Test
    fun crossChatMemoryEnabledFollowsExistingMemoryScope() {
        // crossChatMemory == true → 기존 memoryScope 를 따른다
        assertTrue(SessionIsolation.shouldInjectGlobalMemory("어", true, MemoryScope.BASIC))
        assertTrue(SessionIsolation.shouldInjectGlobalMemory("어", true, MemoryScope.FULL))
        assertTrue(SessionIsolation.shouldInjectGlobalMemory("어", true, MemoryScope.MANUAL_ONLY))
        assertFalse(SessionIsolation.shouldInjectGlobalMemory("어", true, MemoryScope.OFF))
    }

    @Test
    fun autoExtractOnlyWhenCrossChatSharingIsEnabled() {
        // 기본 격리: 자동 전역 기억 추출 차단
        assertFalse(SessionIsolation.allowsAutoExtract(false, MemoryScope.BASIC))
        assertFalse(SessionIsolation.allowsAutoExtract(false, MemoryScope.FULL))
        // 공유를 켜면 기존 memoryScope autoExtracts 규칙
        assertTrue(SessionIsolation.allowsAutoExtract(true, MemoryScope.BASIC))
        assertTrue(SessionIsolation.allowsAutoExtract(true, MemoryScope.FULL))
        assertFalse(SessionIsolation.allowsAutoExtract(true, MemoryScope.MANUAL_ONLY))
        assertFalse(SessionIsolation.allowsAutoExtract(true, MemoryScope.OFF))
        // 선톡은 어떤 경우에도 전역 기억 금지
        assertFalse(SessionIsolation.proactiveAllowsGlobalMemory())
    }

    @Test
    fun localContextKeepsImmediateAiQuestionEvenWhenCompacted() {
        // 직전 AI 질문이 포함된다
        val prior = listOf(
            "사용자" to "기아 커넥트 기능 알아봐줘",
            "모카" to "기아 커넥트 기능은 좀 알아봤어?",
        )
        val ctx = SessionIsolation.localContext(prior, "어")
        assertTrue(ctx.contains("기아 커넥트 기능은 좀 알아봤어?"))

        // 긴 대화 끝의 바로 앞 AI 질문도 반드시 남는다
        val longPrior = (1..12).map { i ->
            (if (i % 2 == 0) "사용자" else "모카") to ("대화 내용 $i " + "가".repeat(80))
        } + ("모카" to "그럼 플레이스토어에서 찾아볼까?")
        val longCtx = SessionIsolation.localContext(longPrior, "어")
        assertTrue(longCtx.contains("그럼 플레이스토어에서 찾아볼까?"))
        assertTrue(longCtx.length <= 1200)

        // 빈 약속 턴은 강제로 붙이지 않는다
        val deferred = listOf("모카" to "바로 낼게. 기다려")
        assertFalse(SessionIsolation.localContext(deferred, "어").contains("기다려"))
    }

    // ─────────── ② AgentEngine 적용 검증 ───────────

    @Test
    fun agentEngineGatesEveryGlobalMemoryPathThroughSessionIsolation() {
        val e = mainSrc("agent/AgentEngine.kt")
        // memoryBlock / memorySuffix 는 SessionIsolation 게이트를 통과해야만 전역 기억을 반환한다
        assertTrue(e.contains("private fun memoryBlock(userText: String = \"\", allowGlobalMemory: Boolean = true): String"))
        assertTrue(e.contains("if (!allowGlobalMemory) return \"\""))
        assertTrue(e.contains("if (!SessionIsolation.shouldInjectGlobalMemory(userText, app.settings.crossChatMemory, app.settings.memoryScope)) return \"\""))
        assertTrue(e.contains("private fun memorySuffix(userText: String = \"\", allowGlobalMemory: Boolean = true): String"))
        // Prompt.memoryBlock 을 직접 부르는 곳은 게이트를 통과한 memoryBlock 한 곳뿐
        val directPromptMemory = Regex("Prompt\\.memoryBlock\\(").findAll(e).count()
        assertEquals(1, directPromptMemory)
        // app.memory.items.value 직접 노출은 게이트 통과한 두 곳(runDevice Prompt.buildUser + memoryBlock)과 추출 목록뿐
        assertTrue(e.contains("if (!SessionIsolation.shouldInjectGlobalMemory(goal, app.settings.crossChatMemory, app.settings.memoryScope)) emptyList()"))
        assertTrue(e.contains("else app.memory.items.value.sortedBy { it.time }.takeLast(30).map { it.text }"))
        // 인자 없는 memorySuffix() 무게이트 호출이 남아 있지 않다
        assertFalse(e.contains("memorySuffix()"))
        assertFalse(e.contains("memoryBlock().take"))
        // 자동 전역 기억 추출은 crossChatMemory 가 켜졌을 때만
        assertTrue(e.contains("if (!SessionIsolation.allowsAutoExtract(app.settings.crossChatMemory, scope)) return"))
        assertTrue(e.contains("if (!SessionIsolation.allowsAutoExtract(app.settings.crossChatMemory, app.settings.memoryScope)) return@runCatching"))
        // 명시적 remember 도구는 그대로 허용(격리와 무관)
        assertTrue(e.contains("app.memory.add(t)"))
        // 모든 주요 경로가 goal 기준 게이트를 쓴다
        for (key in listOf(
            "memorySuffix(goal)",
            "memorySuffix(goal) + (if (personality.isEmpty())",
            "chatSystem(voice, goal)",
            "chatSystem(voiceCall: Boolean = false, userText: String = \"\", allowGlobalMemory: Boolean = true)",
            "localChatSystem(goal)",
            "quickChatSystem(goal)",
            "voiceQuickChatSystem(command)",
        )) assertTrue("AgentEngine 에서 '$key' 사용", e.contains(key))
    }

    @Test
    fun proactiveNudgeNeverUsesGlobalMemoryAndMatchesRoomNetworkState() {
        val e = mainSrc("agent/AgentEngine.kt")
        val proactive = e.substring(e.indexOf("private suspend fun runProactiveNudge("), e.indexOf("private fun resetProactiveClaim()"))
        // 선톡은 전역 기억을 절대 쓰지 않는다
        assertTrue(proactive.contains("allowGlobalMemory = false"))
        assertTrue(proactive.contains("localChatSystem(\"\", allowGlobalMemory = false)"))
        assertTrue(proactive.contains("chatSystem(false, \"\", allowGlobalMemory = false)"))
        assertFalse(proactive.contains("memorySuffix("))
        // 선톡 직전 단일 네트워크 판정 + 방 모드 일치 (온라인 선톡 → 로컬 답 불일치 방지)
        assertTrue(proactive.contains("val offlineNow = !app.router.refreshOnline()"))
        assertTrue(proactive.contains("val localTurn = localRoom || offlineNow"))
        assertTrue(proactive.contains("localOnly = localTurn"))
        assertTrue(proactive.contains("hedgeAfterMs = if (localTurn) -1L else 6_000L"))
        assertTrue(e.contains("val targetLocalOnly = currentSession()?.isLocalOnly == true || currentLocalOnly"))
        assertTrue(e.contains("runProactiveNudge(targetSid, targetLocalOnly)"))
    }

    @Test
    fun singleNetworkDecisionBeforeRoutingInSubmitAndModelRouter() {
        val r = mainSrc("ai/ModelRouter.kt")
        assertTrue(r.contains("fun refreshOnline(): Boolean"))
        assertTrue(r.contains("val on = !isOffline()"))
        assertTrue(r.contains("if (_online.value != on) _online.value = on"))
        assertTrue(r.contains("return on"))
        // watchNetwork 도 같은 판정을 쓴다
        val watch = r.substring(r.indexOf("fun watchNetwork()"), r.indexOf("fun forgiveNetworkErrors()"))
        assertTrue(watch.contains("refreshOnline()"))
        // 매 턴 라우팅 직전 단일 판정
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val offline = !app.router.refreshOnline()"))
        assertFalse(e.contains("val offline = runCatching { app.router.isOffline() }.getOrDefault(false)"))
    }

    @Test
    fun localModelPromptGetsCurrentRoomContextAndHallucinationGuard() {
        val e = mainSrc("agent/AgentEngine.kt")
        val local = e.substring(e.indexOf("private fun localChatSystem("), e.indexOf("private fun quickChatSystem("))
        assertTrue(local.contains("이전 대화에 없는 앱·게임·주제를 임의로 지어내거나 기억에서 꺼내지 마라"))
        assertTrue(local.contains("바로 앞 AI 발화(질문)에는 그 질문에만 짧게 답하라"))
        assertTrue(local.contains("도구 없이 할 수 없으면 솔직히 말한다"))
        val runChat = e.substring(e.indexOf("private suspend fun runChat("), e.indexOf("private suspend fun runImageChat("))
        assertTrue(runChat.contains("val localContext = if (isLocal) SessionIsolation.localContext(prior, goal) else conversation"))
        assertTrue(runChat.contains("localChatSystem(goal)"))
    }

    @Test
    fun emptyPromiseGuardWiredForEveryModelInChatPath() {
        val e = mainSrc("agent/AgentEngine.kt")
        val runChat = e.substring(e.indexOf("private suspend fun runChat("), e.indexOf("private suspend fun runImageChat("))
        // 로컬·온라인 공통 runChat 한 곳에서 후처리 (도구·위임 없이 끝난 응답만)
        assertTrue(runChat.contains("EmptyPromiseGuard.shouldBlock(finalText, toolExecuted = false)"))
        assertTrue(runChat.contains("finalText = EmptyPromiseGuard.REPLACEMENT_MESSAGE"))
        assertTrue(runChat.contains("replyStreamed = false"))
        assertTrue(runChat.contains("set { it.copy(streamText = \"\") }"))
        // 위임(delegateGoal)이 있으면 실제 runDevice 실행이 이어지므로 가드 제외
        assertTrue(runChat.contains("if (delegateGoal == null && EmptyPromiseGuard.shouldBlock(finalText, toolExecuted = false))"))
        // 로컬 재시도 가드보다 뒤, status = "done" 앞에 배치
        assertTrue(runChat.indexOf("EmptyPromiseGuard.shouldBlock") > runChat.indexOf("LocalReplyGuard.isDeferredEmptyPromise"))
        assertTrue(runChat.indexOf("EmptyPromiseGuard.shouldBlock") < runChat.indexOf("status = \"done\""))
    }

    // ─────────── ③ EmptyPromiseGuard 순수 로직 ───────────

    @Test
    fun emptyExecutionPromisesAreBlockedWithoutToolExecution() {
        for (reply in listOf(
            "지금 바로 실행해 드리겠습니다.",
            "실행하겠습니다.",
            "열어 드릴게요.",
            "열어 드릴게",
            "정리 시작할게.",
            "지금 바로 시작할게.",
            "지금 바로 실행해 드리겠습니다",
            "플레이스토어에 있는 '열기구 게임 이스터에그'를 실행해 달라는 요청이셨죠. 지금 바로 실행해 드리겠습니다.",
            "바로 확인해 드리겠습니다.",
            "삭제하겠습니다.",
            "다운로드 받아 드릴게.",
            "설치 시작할게.",
        )) {
            assertTrue("빈 약속이어야 한다: $reply", EmptyPromiseGuard.shouldBlock(reply, toolExecuted = false))
            assertEquals(EmptyPromiseGuard.REPLACEMENT_MESSAGE, EmptyPromiseGuard.apply(reply, toolExecuted = false))
        }
    }

    @Test
    fun realToolExecutionQuestionOrExplanationIsNotBlocked() {
        // 도구·조작 AI 위임으로 실제 실행이 이어지면 절대 건드리지 않는다
        assertFalse(EmptyPromiseGuard.shouldBlock("지금 바로 실행해 드리겠습니다.", toolExecuted = true))
        assertEquals("지금 바로 실행해 드리겠습니다.", EmptyPromiseGuard.apply("지금 바로 실행해 드리겠습니다.", toolExecuted = true))
        // 질문은 실행 약속이 아니다
        assertFalse(EmptyPromiseGuard.shouldBlock("실행해 드릴까요?", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("열어 볼래?", toolExecuted = false))
        // 인용
        assertFalse(EmptyPromiseGuard.shouldBlock("아까 실행하겠다고 했잖아.", toolExecuted = false))
        // 설명·안내 약속은 실행 약속이 아니다
        assertFalse(EmptyPromiseGuard.shouldBlock("설명해 드릴게.", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("알려 드릴게요.", toolExecuted = false))
        // 이미 완료된 보고·일반 대화
        assertFalse(EmptyPromiseGuard.shouldBlock("정리했어.", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("안녕! 뭐 도와줄까?", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.shouldBlock("", toolExecuted = false))
        assertFalse(EmptyPromiseGuard.hasExecutionPromise("그건 좋은 생각이야."))
        assertEquals("그냥 대화야.", EmptyPromiseGuard.apply("그냥 대화야.", toolExecuted = false))
    }

    // ─────────── ④ composerBeam 테두리 고정 + Shader 행렬 회전 ───────────

    @Test
    fun composerBeamKeepsOutlineFixedAndRotatesOnlyShaderMatrix() {
        val g = mainSrc("ui/LiquidGlass.kt")
        val beam = g.substring(g.indexOf("fun Modifier.composerBeam("), g.indexOf("fun ThinkingShimmerText("))
        // 기존 outline 을 통째로 회전하던 rotate 블록 완전 부재
        assertFalse("composerBeam 에 rotate( 가 남아 있으면 안 된다", beam.contains("rotate("))
        assertFalse(beam.contains("Brush.sweepGradient"))
        // ShaderBrush + SweepGradient + localMatrix(setRotate) 회전
        assertTrue(beam.contains("android.graphics.Matrix()"))
        assertTrue(beam.contains("setRotate(if (reduce) 0f else angle, center.x, center.y)"))
        assertTrue(beam.contains("android.graphics.SweepGradient("))
        assertTrue(beam.contains("setLocalMatrix(matrix)"))
        assertTrue(beam.contains("ShaderBrush(shader)"))
        assertTrue(beam.contains("colors.map { it.toArgb() }.toIntArray()"))
        // outline 은 고정된 Path 로 clip — 테두리 밖으로 1px도 나가지 않는다
        assertTrue(beam.contains("val outlinePath = Path().apply { addOutline(outline) }"))
        assertTrue(beam.contains("clipPath(outlinePath) {"))
        assertTrue(beam.contains("drawOutline(outline, brush, alpha = beam, style = Stroke(w))"))
        // Reduce Motion 존중 유지
        assertTrue(beam.contains("if (reduce) 0f else angle"))
        // 빔 상수·색 계약 유지
        assertTrue(beam.contains("LiquidGlassTokens.BEAM_GLOW_ALPHA"))
        assertTrue(beam.contains("targetValue = 360f"))
        val colors = composerBeamColors(LiquidGlassDark)
        assertEquals(6, colors.size)
        assertEquals(Color.Transparent, colors[2])
    }

    // ─────────── ⑤ 1.0.106 디자인 계약 보존 ───────────

    @Test
    fun v1106AchromaticWaterDropDesignContractPreserved() {
        // 무채색 초투명 물방울 토큰
        assertEquals(Color(0xFF141416), LiquidGlassTokens.DARK_CANVAS)
        assertEquals(Color(0xFFF4F4F6), LiquidGlassTokens.LIGHT_CANVAS)
        assertTrue(LiquidGlassTokens.DARK_GLASS_TINT_ALPHA in 0.06f..0.11f)
        val g = mainSrc("ui/LiquidGlass.kt")
        for (marker in listOf("fun Modifier.liquidPress(", "fun Modifier.messageEnterMotion(", "LIQUID_GLASS_AGSL")) {
            assertTrue("1.0.106 계약 $marker", g.contains(marker))
        }
        // 1.0.108 — 화면에 그리던 가짜 물방울 그림 제거
        assertFalse(g.contains("SCREEN_DEW_DROPS"))
        assertFalse(g.contains("fun ScreenDewDrops("))
        assertTrue(g.contains("CHROMATIC_STRENGTH_PX = 0.85f"))
        // TopBar 해체 계약 유지
        val h = mainSrc("ui/HomeScreen.kt")
        val top = h.substring(h.indexOf("private fun TopBar("), h.indexOf("private fun GlassIconButton("))
        assertFalse("고정 상단 바 제거 유지", top.contains("barShape"))
        assertTrue(top.contains("GlassIconButton(Glyph.MENU, onMenu, size = 44.dp, iconSize = 19.dp"))
    }

    // ─────────── ⑥ 버전 107 / README ───────────

    @Test
    fun versionBumpedTo1107AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(118, code)
        assertTrue(props.contains("versionName=1.0.118"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.107"))
        assertTrue(readme.contains("Version1107Test.kt"))
        for (kw in listOf(
            "SessionIsolation", "EmptyPromiseGuard", "crossChatMemory", "shouldInjectGlobalMemory",
            "allowsAutoExtract", "refreshOnline", "localContext", "allowGlobalMemory", "setRotate", "clipPath",
            "composerBeam", "채팅방 간 기억 공유", "방 격리",
        )) {
            assertTrue("README 에 $kw", readme.contains(kw))
        }
        assertTrue("1.0.107 이 1.0.106 위에 있다", readme.indexOf("## NOX 1.0.107") in 0 until readme.indexOf("## NOX 1.0.106"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1107Test.kt").isFile)
        assertEquals(118, BuildConfig.VERSION_CODE)
        assertEquals("1.0.118", BuildConfig.VERSION_NAME)
    }
}
