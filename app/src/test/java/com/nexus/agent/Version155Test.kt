package com.nexus.agent

import com.nexus.agent.agent.BackgroundWebEngine
import com.nexus.agent.agent.BackgroundWebPolicy
import com.nexus.agent.agent.Prompt
import com.nexus.agent.ai.IntentGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.55 —
 * ① 백그라운드 요청 라우팅("뒤에서 / 백그라운드 / 숨겨서 / 따로 띄워 / 조용히 처리 / 해 놔") → Gate.DEVICE
 * ② "OS 보안상/백그라운드라서 할 수 없다" 거절 문구 제거 + 거절 변형 차단(Prompt.looksLikeRefusal · REFUSAL_WARNING)
 * ③ BackgroundWebEngine: 숨겨진 WebView 가상 뷰포트 1080×1920 measure/layout + INVISIBLE + SPA DOM 안정 대기 + React 호환 클릭·입력
 * ④ ✨ 프롬프트 자동수정 토글(Settings.autoRewritePrompt · HomeScreen/OtherScreens) + FAST 모델 2초 타임아웃·원문 폴백·단문 건너뛰기·캡션
 * ⑤ 버전 55
 */
class Version155Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun promptSrc() = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
    private fun bgSrc() = src("src/main/java/com/nexus/agent/agent/BackgroundWebEngine.kt")
    private fun gateSrc() = src("src/main/java/com/nexus/agent/ai/IntentGate.kt")
    private fun settingsSrc() = src("src/main/java/com/nexus/agent/data/Settings.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun otherSrc() = src("src/main/java/com/nexus/agent/ui/OtherScreens.kt")
    private fun historySrc() = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")

    // ─────────── ① 백그라운드 요청 라우팅 ───────────

    @Test fun backgroundCommandsGoToDeviceGate() {
        // "뒤에서 / 백그라운드로 / 숨겨서 / 따로 띄워서 / 조용히 처리 / 해 놔" + 조작·웹·앱 요청 → Gate.DEVICE
        for (t in listOf(
            "뒤에서 유튜브 틀어줘",
            "백그라운드로 노션에 회의록 정리해줘",
            "숨겨서 유튜브 실행해줘",
            "따로 띄워서 카톡 보내줘",
            "조용히 처리해 놔",
            "뒤에서 크롬으로 검색해줘",
            "노션에 회의록 찾아 놔",
            "구글 독스에 보고서 정리해 놔",
        )) {
            assertTrue("기대 DEVICE: $t", IntentGate.decide(t) == IntentGate.Gate.DEVICE)
            assertTrue("기대 isBackgroundCommand: $t", IntentGate.isBackgroundCommand(t))
        }
        // 기존 대화 판별은 그대로
        for (t in listOf("오늘 기분이 별로야", "광합성이 뭐야?", "영어로 번역해줘", "저녁 메뉴 추천해줘", "이 문장 요약해줘")) {
            assertEquals("대화 유지: $t", IntentGate.Gate.CHAT, IntentGate.decide(t))
            assertFalse("대화는 백그라운드 아님: $t", IntentGate.isBackgroundCommand(t))
        }
        // 백그라운드 표현이 없으면 기존 동작 유지
        assertEquals(IntentGate.Gate.DEVICE, IntentGate.decide("유튜브 열어줘"))
        // 백그라운드 정책도 새 표현을 인식한다
        assertTrue(BackgroundWebPolicy.isBackgroundRequest("뒤에서 유튜브 틀어줘"))
        assertTrue(BackgroundWebPolicy.isBackgroundRequest("따로 띄워서 정리해줘"))
        assertTrue(BackgroundWebPolicy.isBackgroundRequest("숨겨서 확인해줘"))
        assertTrue(BackgroundWebPolicy.shouldUseBackground("뒤에서 노션에 회의록 정리해줘"))
        assertFalse(BackgroundWebPolicy.shouldUseBackground("내 화면에서 유튜브 열어 줘"))
        assertTrue(gateSrc().contains("if (isBackgroundCommand(t)) return Gate.DEVICE"))
    }

    // ─────────── ② 백그라운드 거절 절대 차단 ───────────

    @Test fun backgroundRefusalsAreBlockedAndPromptForbidsThem() {
        // 기존에 빠져 있던 백그라운드·OS 보안 거절 변형을 모두 거절로 판별
        for (t in listOf(
            "OS 보안상 백그라운드에서는 할 수 없습니다.",
            "안드로이드 보안 때문에 백그라운드 조작이 불가능합니다.",
            "백그라운드에서는 실행할 수 없어요.",
            "백그라운드라서 할 수 없습니다.",
            "화면 뒤에서 조작할 수 없어요.",
            "앱을 따로 띄울 수 없어요.",
            "이 작업은 직접 해야 해요.",
            "이 작업은 백그라운드에서 처리할 수 없어요.",
            "사용자가 직접 해 주셔야 합니다.",
        )) assertTrue("거절로 걸러야 함: $t", Prompt.looksLikeRefusal(t))
        // 질문·제안 모양이어도 백그라운드·OS 보안 거절이면 거절로 본다
        assertTrue(Prompt.looksLikeRefusal("OS 보안상 백그라운드에서는 할 수 없어요. 어떻게 할까요?"))
        assertTrue(Prompt.looksLikeRefusal("백그라운드 조작은 불가합니다. 이대로 할까요?"))
        // 실제 성공 보고·일반 답은 거절이 아니다
        assertFalse(Prompt.looksLikeRefusal("백그라운드에서 처리했어요."))
        assertFalse(Prompt.looksLikeRefusal("노션에 회의록을 정리해 뒀어요."))
        assertFalse(Prompt.looksLikeRefusal("유튜브를 열었어요."))
        assertFalse(Prompt.looksLikeRefusal("완료했습니다."))

        // 프롬프트 지시에서 "OS 보안상 백그라운드 조작 불가" 문구를 제거하고 실행을 재촉한다
        assertFalse(BackgroundWebPolicy.PROMPT_HINT.contains("OS 보안상 백그라운드 조작이 불가"))
        assertFalse(BackgroundWebPolicy.PROMPT_HINT.contains("그때만 open_app"))
        assertTrue(BackgroundWebPolicy.PROMPT_HINT.contains("절대 'OS 보안상/백그라운드라서 할 수 없다'고 거절하지 마라"))
        assertTrue(BackgroundWebPolicy.PROMPT_HINT.contains("background_web"))
        assertTrue(BackgroundWebPolicy.PROMPT_HINT.contains("open_app"))
        assertTrue(BackgroundWebPolicy.REFUSAL_WARNING.contains("background_web"))
        assertTrue(BackgroundWebPolicy.REFUSAL_WARNING.contains("open_app"))
        // SYSTEM 프롬프트 규칙 12 도 같은 방향으로 바뀌었다
        assertTrue(Prompt.SYSTEM.contains("12. 백그라운드 웹"))
        assertTrue(Prompt.SYSTEM.contains("절대 'OS 보안상/백그라운드라서 할 수 없다'고 거절하지 마라"))
        assertFalse(Prompt.SYSTEM.contains("OS 보안상 백그라운드 조작이 불가하므로"))
        assertTrue(Prompt.EXECUTION_AGENT_LINE.contains("OS 보안상 백그라운드라서 할 수 없다"))

        // AgentEngine 은 거절이면 백그라운드 전용 경고로 즉시 재촉한다
        val e = engineSrc()
        assertTrue(e.contains("private fun refusalWarning(backgroundHint: Boolean): String"))
        assertTrue(e.contains("BackgroundWebPolicy.REFUSAL_WARNING"))
        assertTrue(e.contains("warnings += refusalWarning(backgroundHint)"))
        assertFalse(e.contains("warnings += \"직전 응답은 화면을 조작할 수 없다는 거절이었다. \" + Prompt.REFUSAL_WARNING"))
    }

    // ─────────── ③ 숨겨진 WebView 가상 뷰포트·SPA 안정성 ───────────

    @Test fun hiddenWebViewUsesVirtualViewportAndSpaFriendlyDom() {
        assertEquals(1080, BackgroundWebEngine.VIRTUAL_WIDTH)
        assertEquals(1920, BackgroundWebEngine.VIRTUAL_HEIGHT)
        assertTrue(BackgroundWebEngine.DOM_SETTLE_MS in 500L..5_000L)
        val bg = bgSrc()
        // GONE·0×0 대신 INVISIBLE + 실제 measure/layout(1080×1920)
        assertTrue(bg.contains("w.visibility = View.INVISIBLE"))
        assertFalse(bg.contains("w.visibility = View.GONE"))
        assertTrue(bg.contains("View.MeasureSpec.makeMeasureSpec(VIRTUAL_WIDTH, View.MeasureSpec.EXACTLY)"))
        assertTrue(bg.contains("View.MeasureSpec.makeMeasureSpec(VIRTUAL_HEIGHT, View.MeasureSpec.EXACTLY)"))
        assertTrue(bg.contains("w.layout(0, 0, VIRTUAL_WIDTH, VIRTUAL_HEIGHT)"))
        assertTrue(bg.contains("private fun applyVirtualViewport(w: WebView)"))
        assertTrue(bg.contains("applyVirtualViewport(w)"))
        // SPA 안정화: 메인 프레임 리다이렉트 허용 + about:blank 무시 + DOM 안정 대기 + 타임아웃 시 false
        assertTrue(bg.contains("override fun shouldOverrideUrlLoading"))
        assertTrue(bg.contains("about:blank"))
        assertTrue(bg.contains("private suspend fun awaitDomSettled(w: WebView"))
        assertTrue(bg.contains("awaitDomSettled(w)"))
        assertTrue(bg.contains("kotlinx.coroutines.withTimeoutOrNull(timeoutMs)"))
        assertTrue(bg.contains("javaScriptCanOpenWindowsAutomatically = false"))
        assertTrue(bg.contains("setSupportMultipleWindows(false)"))
        assertTrue(bg.contains("NOXBackground/1.55"))

        // React·SPA 호환 클릭: 보이는 요소 우선(getBoundingClientRect/vis) + PointerEvent/MouseEvent + click()
        val click = BackgroundWebEngine.clickJs("#btn", "저장")
        assertTrue(click.contains("getBoundingClientRect"))
        assertTrue(click.contains("PointerEvent"))
        assertTrue(click.contains("MouseEvent"))
        assertTrue(click.contains("pointerdown"))
        assertTrue(click.contains("mousedown"))
        assertTrue(click.contains("mouseup"))
        assertTrue(click.contains(".click()"))
        assertTrue(click.contains("querySelectorAll"))
        assertTrue(click.contains("NOT_FOUND"))
        // 입력: 보이는 입력란 우선 + label 매칭 후보 + React 네이티브 setter + InputEvent
        val type = BackgroundWebEngine.typeJs("#id", "pw123", true)
        assertTrue(type.contains("getBoundingClientRect"))
        assertTrue(type.contains("firstVis"))
        assertTrue(type.contains("InputEvent"))
        assertTrue(type.contains("dispatchEvent"))
        assertTrue(type.contains("Enter"))
        assertTrue(type.contains("TYPED:"))
        assertFalse(type.contains("return 'TYPED:'+el.value"))
    }

    // ─────────── ④ ✨ 프롬프트 자동수정 ───────────

    @Test fun autoRewriteSettingAndUiToggles() {
        val s = settingsSrc()
        assertTrue(s.contains("var autoRewritePrompt: Boolean"))
        assertTrue(s.contains("p.getBoolean(\"auto_rewrite_prompt\", AUTO_REWRITE_PROMPT_DEFAULT)"))
        assertTrue(s.contains("const val AUTO_REWRITE_PROMPT_DEFAULT = false"))
        // 설정 화면 ToggleRow 와 `+` 시트 AbilityToggleRow
        assertTrue(otherSrc().contains("ToggleRow(\"✨ 프롬프트 자동수정\""))
        assertTrue(otherSrc().contains("s.autoRewritePrompt"))
        assertTrue(homeSrc().contains("app.settings.autoRewritePrompt"))
        assertTrue(homeSrc().contains("AbilityToggleRow(Glyph.PENCIL, \"✨ 프롬프트 자동수정\""))
        assertTrue(homeSrc().contains("val autoRewritePrompt = remember(settingsVer) { app.settings.autoRewritePrompt }"))
        // 말풍선 캡션
        assertTrue(homeSrc().contains("Prompt.refinedPromptCaption(item.refinedPrompt)"))
        assertTrue(engineSrc().contains("val refinedPrompt: String = \"\""))
        assertTrue(historySrc().contains("o.put(\"refinedPrompt\", m.refinedPrompt)"))
        assertTrue(historySrc().contains("refinedPrompt = m.optString(\"refinedPrompt\")"))
        assertEquals("✨ 프롬프트 자동수정", Prompt.PROMPT_AUTO_REWRITE_LABEL)
        assertEquals(2_000L, Prompt.PROMPT_AUTO_REWRITE_TIMEOUT_MS)
    }

    @Test fun autoRewriteSkipsShortChatAndInstantCommands() {
        // 인사·감탄·ㅋㅋ·초단문·즉시 명령(FastPath/QuickCommands)은 건너뛴다
        for (t in listOf("응", "ㅋㅋ", "ㅋㅋㅋㅋㅋ", "안녕 ㅎㅎ", "고마워!", "뒤로", "홈", "볼륨 올려", "음소거", "스크린샷 찍어줘", "타이머 3분", "유튜브 열어줘", "😀😀😀", "굿")) {
            assertFalse("건너뛰어야 함: $t", Prompt.shouldAutoRewrite(t))
        }
        // 오타·구어체·모호한 요청은 다듬는다
        for (t in listOf("화산중 날씨 알려줘", "이거 수정해 놔", "노션에 회의록 정리해줘", "개츠비 토론 자료 좀 만들어줘")) {
            assertTrue("다듬어야 함: $t", Prompt.shouldAutoRewrite(t))
        }
        // 코드 블록은 그대로 둔다
        assertFalse(Prompt.shouldAutoRewrite("```kotlin\nprintln(1)\n```"))
    }

    @Test fun autoRewritePromptCleaningFallbackAndCaption() {
        val sys = Prompt.PROMPT_AUTO_REWRITE_SYSTEM
        assertTrue(sys.contains("핵심 의도"))
        assertTrue(sys.contains("원문 그대로"))
        assertTrue(sys.contains("지어내거나 추측하지 않는다"))
        assertTrue(Prompt.autoRewriteUser("화산중 날씨 알려줘").contains("화산중 날씨 알려줘"))

        // 깨끗한 결과는 그대로, 머리말·따옴표·코드 펜스는 걷어 낸다
        assertEquals("화산중의 오늘 날씨를 알려 줘", Prompt.cleanAutoRewrite("화산중 날씨 알려줘", "화산중의 오늘 날씨를 알려 줘"))
        assertEquals("화산중의 오늘 날씨를 알려 줘", Prompt.cleanAutoRewrite("화산중 날씨 알려줘", "다듬은 프롬프트: \"화산중의 오늘 날씨를 알려 줘\""))
        // 실패·빈 응답·동일·거절·과도한 확장은 원문 폴백
        assertEquals("화산중 날씨 알려줘", Prompt.cleanAutoRewrite("화산중 날씨 알려줘", null))
        assertEquals("화산중 날씨 알려줘", Prompt.cleanAutoRewrite("화산중 날씨 알려줘", "   "))
        assertEquals("화산중 날씨 알려줘", Prompt.cleanAutoRewrite("화산중 날씨 알려줘", "화산중 날씨 알려줘"))
        assertEquals("화산중 날씨 알려줘", Prompt.cleanAutoRewrite("화산중 날씨 알려줘", "죄송하지만 그 요청은 처리할 수 없습니다."))
        assertEquals("화산중 날씨 알려줘", Prompt.cleanAutoRewrite("화산중 날씨 알려줘", "가".repeat(600) + "입니다"))
        // 캡션
        val cap = Prompt.refinedPromptCaption("화산중의 오늘 날씨를 알려 줘")
        assertTrue(cap.startsWith("✨ 다듬은 프롬프트: "))
        assertTrue(cap.contains("화산중의 오늘 날씨를 알려 줘"))
    }

    @Test fun autoRewriteWiredIntoEngineWithFastModelAndFallback() {
        val e = engineSrc()
        // start() 래퍼: 토글·자격 조건 확인 후 FAST 모델로 다듬고 원문 말풍선에 캡션을 붙여 본 작업 실행
        assertTrue(e.contains("private fun start(goal: String"))
        assertTrue(e.contains("private fun startInternal(goal: String"))
        assertTrue(e.contains("app.settings.autoRewritePrompt"))
        assertTrue(e.contains("Prompt.shouldAutoRewrite(goal)"))
        assertTrue(e.contains("private suspend fun refinePrompt(goal: String): String"))
        assertTrue(e.contains("Prompt.PROMPT_AUTO_REWRITE_TIMEOUT_MS"))
        assertTrue(e.contains("domain = TaskDomain.FAST, intent = IntentKind.SMALL_TALK"))
        assertTrue(e.contains("Prompt.PROMPT_AUTO_REWRITE_SYSTEM"))
        assertTrue(e.contains("Prompt.autoRewriteUser(t)"))
        assertTrue(e.contains("Prompt.cleanAutoRewrite(t, out)"))
        assertTrue(e.contains("private fun markRefinedPrompt(original: String, refined: String)"))
        assertTrue(e.contains("markRefinedPrompt(goal, refined)"))
        assertTrue(e.contains("startInternal(refined, attachments, echoUser = false"))
        // 실패/타임아웃 시 원문 폴백 (withTimeoutOrNull + cleanAutoRewrite 가 원문 반환)
        assertTrue(e.contains("kotlinx.coroutines.withTimeoutOrNull(Prompt.PROMPT_AUTO_REWRITE_TIMEOUT_MS)"))
        assertTrue(promptSrc().contains("if (c.isEmpty()) return raw"))
    }

    // ─────────── ⑤ 버전 55 ───────────

    @Test fun versionIs155() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=55"))
        assertTrue(props.contains("versionName=1.0.55"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.55"))
        assertTrue(readme.contains("Version155Test.kt"))
    }
}
