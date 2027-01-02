package com.nexus.agent

import com.nexus.agent.ui.Greetings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.38 —
 * ① 채팅 이미지·동영상 즉시 표시 (ImagePreview 키 · GeneratedFileCard key · 자동 스크롤 · AgentEngine/ImageChat 즉시 chat 반영)
 * ② 플로팅 드로어 → 클로드식 푸시(분할) 사이드바 (NexusRoot BoxWithConstraints Row + expand/shrink)
 * ③ 새 창·< 뒤로가기 제거 → 사이드바 기반 즉시 화면 전환 (Crossfade · TopLevelPage ☰ · 2차만 SubPage)
 * ④ 빈 채팅: 샘플 칩 제거 · NOX 로고 + 시간대별 무작위 인사말 104개 + 오픈 모션
 * ⑤ AI 답변 2000타/분 타이핑 모션 + 회전 로고 (최신 응답에만)
 * ⑥ 전체 탄성 스프링 모션 (NexusMotion.springBouncy/springLowBouncy/springSnappy)
 */
class Version138Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun mainSrc() = src("src/main/java/com/nexus/agent/ui/MainActivity.kt")
    private fun themeSrc() = src("src/main/java/com/nexus/agent/ui/Theme.kt")
    private fun mediaSrc() = src("src/main/java/com/nexus/agent/ui/MediaScreens.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")

    // ─────────── 1. 시간대별 인사말 100개 이상 ───────────

    @Test fun greetingsOver100AndTimeBands() {
        val all = Greetings.all()
        assertTrue("시간대별 인사말은 100개 이상이어야 한다 (실제 ${all.size})", all.size >= 100)
        assertEquals("중복 인사말이 없어야 한다", all.size, all.distinct().size)
        assertTrue(Greetings.lateNight.size >= 20)
        assertTrue(Greetings.morning.size >= 25)
        assertTrue(Greetings.day.size >= 25)
        assertTrue(Greetings.evening.size >= 30)
        assertEquals(all.size, Greetings.counts().sum())
        assertTrue(Greetings.lateNight.all { it.isNotBlank() })
        assertTrue(Greetings.morning.all { it.isNotBlank() })
        assertTrue(Greetings.day.all { it.isNotBlank() })
        assertTrue(Greetings.evening.all { it.isNotBlank() })

        // 22:00~04:59 → 늦은 밤
        assertEquals(Greetings.lateNight, Greetings.poolForHour(22))
        assertEquals(Greetings.lateNight, Greetings.poolForHour(23))
        assertEquals(Greetings.lateNight, Greetings.poolForHour(0))
        assertEquals(Greetings.lateNight, Greetings.poolForHour(4))
        // 05:00~11:59 → 아침
        assertEquals(Greetings.morning, Greetings.poolForHour(5))
        assertEquals(Greetings.morning, Greetings.poolForHour(11))
        // 12:00~16:59 → 점심/낮
        assertEquals(Greetings.day, Greetings.poolForHour(12))
        assertEquals(Greetings.day, Greetings.poolForHour(16))
        // 17:00~21:59 → 저녁
        assertEquals(Greetings.evening, Greetings.poolForHour(17))
        assertEquals(Greetings.evening, Greetings.poolForHour(21))
        // 음수·24 이상 시간도 안전하게 정규화
        assertEquals(Greetings.lateNight, Greetings.poolForHour(24))
        assertEquals(Greetings.evening, Greetings.poolForHour(-3))

        // 무작위·시드 선택 모두 해당 시간대 안에서만
        for (h in 0..23) {
            val pool = Greetings.poolForHour(h)
            repeat(20) { assertTrue(Greetings.pickRandom(h) in pool) }
            repeat(5) { s -> assertTrue(Greetings.pick(h, 12345L + s) in pool) }
        }
        // 무작위 선택은 여러 번 돌리면 2종류 이상 나온다
        val seen = (0 until 40).map { Greetings.pickRandom(20) }.toSet()
        assertTrue(seen.size >= 2)

        // 예시 문구 포함
        assertTrue(all.any { it.contains("늦은 밤") })
        assertTrue(all.any { it.contains("좋은 아침") })
        assertTrue(all.any { it.contains("점심") })
        assertTrue(all.any { it.contains("오늘 하루는 어땠어요") })

        // 2000타/분 상수
        assertEquals(2000, Greetings.REPLY_CHARS_PER_MINUTE)
        assertEquals(30L, Greetings.REPLY_TYPING_INTERVAL_MS)
        val cpm = 60_000L / Greetings.REPLY_TYPING_INTERVAL_MS
        assertTrue("분당 타수가 약 2000타여야 한다 ($cpm)", cpm in 1900L..2100L)
    }

    // ─────────── 2. 빈 화면 로고·인사말·타이핑·스프링 모션 ───────────

    @Test fun emptyChatHasLogoGreetingMotionAndNoSampleChips() {
        val home = homeSrc()
        // 추천 프롬프트/예시 샘플 칩 전부 제거
        assertFalse("빈 화면 샘플 칩(chatSuggestions)이 남아 있으면 안 된다", home.contains("chatSuggestions"))
        assertFalse(home.contains("ChatSuggestion"))
        assertFalse(home.contains("onPick(s.text)"))
        assertFalse(home.contains("chatSuggestions.forEach"))
        // 빈 화면: 1.0.106 글 최소화 — 짧고 친화적인 한 마디("안녕"/"듣고 있어") · 긴 시간대 인사말/타자 모션 제거
        assertTrue(home.contains("fun NoxLogoMark("))
        assertTrue(home.contains("painterResource(R.drawable.ic_launcher_foreground)"))
        // 1.0.104 — 빈 화면 로고는 LiquidResonanceOrb + 스프링 진입 스케일로 교체
        assertTrue(home.contains("scaleX = orbScale"))
        assertTrue(home.contains("NoxLogoMark(Modifier.size(132.dp), tint = NexusColors.Mist)"))
        assertTrue(home.contains("Spring.DampingRatioMediumBouncy"))
        assertTrue(home.contains("if (listening) \"듣고 있어\" else greeting.take(typed)"))
        // AI 답변 2000타 타이핑 + 회전 로고 (최신 응답에만)
        assertTrue(home.contains("allowTyping: Boolean = true"))
        assertTrue(home.contains("Greetings.REPLY_TYPING_INTERVAL_MS"))
        assertTrue(home.contains("Greetings.FRESH_REPLY_WINDOW_MS"))
        assertTrue(home.contains("fun NoxTypingLogo("))
        assertTrue(home.contains("NoxTypingLogo(typing = typingActive"))
        assertTrue(home.contains("allowTyping = idx == chat.lastIndex"))
        assertTrue(home.contains("rotationZ = spin.value"))
        // 탄성 스프링 모션 헬퍼 + 적용
        assertTrue(themeSrc().contains("fun <T> springBouncy("))
        assertTrue(themeSrc().contains("fun <T> springLowBouncy("))
        assertTrue(themeSrc().contains("fun <T> springSnappy("))
        assertTrue(themeSrc().contains("Spring.DampingRatioMediumBouncy"))
        // 1.0.42 — bouncyClick 은 가벼운 스냅 스프링(StiffnessHigh)으로 변경, 말풍선 등장은 springLowBouncy 유지
        assertTrue(themeSrc().contains("Spring.StiffnessHigh"))
        assertTrue(themeSrc().contains("fun <T> springLowBouncy("))
        assertTrue(home.contains("NexusMotion.springBouncy"))
        assertTrue(home.contains("NexusMotion.springLowBouncy"))
        assertTrue(home.contains("NexusMotion.springSnappy"))
        assertTrue(home.contains("animateContentSize(NexusMotion.springSnappy())"))
    }

    // ─────────── 3. 이미지 즉시 표시 ───────────

    @Test fun imageShowsImmediately() {
        val media = mediaSrc()
        assertTrue("ImagePreview 는 길이·수정시각까지 캐시 키에 넣는다",
            media.contains("remember(file.absolutePath, file.length(), file.lastModified())"))
        val home = homeSrc()
        assertTrue(home.contains("key(imgFile.absolutePath, imgFile.length(), imgFile.lastModified())"))
        assertTrue(home.contains("LaunchedEffect(chat.size, lastGeneratedCount)"))
        assertTrue(home.contains("val lastGeneratedCount = chat.lastOrNull()?.generatedFiles?.size ?: 0"))
        val e = engineSrc()
        // addChat: _chat 즉시 emit → 세션 저장 (1.0.46 — touch 파라미터 포함 · 전환된 이전 방 가드 뒤)
        val addStart = e.indexOf("fun addChat(item: ChatItem)")
        val add = e.substring(addStart, addStart + 1200) // 1.0.124 — addChat 에 공통 <bubble> 스트리퍼가 추가되어 창을 넓힘
        assertTrue(add.indexOf("_chat.value =") in 0 until add.indexOf("persistCurrentSession("))
        // runImageChat / runVideoChat: 결과 addChat 이 running=false 보다 먼저
        val img = e.substring(e.indexOf("private suspend fun runImageChat("), e.indexOf("private suspend fun runVideoChat("))
        assertTrue(img.contains("generatedFiles = listOfNotNull(out.file)"))
        assertTrue(img.indexOf("addChat(") >= 0 && img.indexOf("addChat(") < img.indexOf("running = false"))
        val vid = e.substring(e.indexOf("private suspend fun runVideoChat("), e.indexOf("// ─────────── 1.0.36: 제미나이 Guided Learning식 학습 모드"))
        assertTrue(vid.contains("generatedFiles = listOfNotNull(out.file)"))
        assertTrue(vid.indexOf("addChat(") >= 0 && vid.indexOf("addChat(") < vid.indexOf("running = false"))
        // ImageChatStore: 결과를 _messages 에 즉시 추가·동기화 후 running=false
        val ic = src("src/main/java/com/nexus/agent/agent/ImageChat.kt")
        val send = ic.substring(ic.indexOf("fun send(text: String"), ic.indexOf("fun stop()"))
        assertTrue(send.contains("_messages.value = _messages.value + ChatItem("))
        assertTrue(send.indexOf("_messages.value = _messages.value + ChatItem(") < send.indexOf("_running.value = false"))
    }

    // ─────────── 4. 푸시 분할 사이드바 · 즉시 화면 전환 ───────────

    @Test fun pushSidebarAndInstantScreenSwitch() {
        val main = mainSrc()
        assertTrue(main.contains("const val PUSH_SIDEBAR_MIN_WIDTH_DP = 600"))
        assertTrue(main.contains("val wide = maxWidth >= PUSH_SIDEBAR_MIN_WIDTH_DP.dp"))
        assertTrue(main.contains("Row(Modifier.fillMaxSize())"))
        assertTrue(main.contains("expandHorizontally("))
        assertTrue(main.contains("shrinkHorizontally("))
        assertTrue(main.contains("Box(Modifier.weight(1f).fillMaxHeight()) { content() }"))
        val root = main.substring(main.indexOf("fun NexusRoot("))
        assertTrue(root.contains("ChatSidebar("))
        assertTrue(root.contains("onMenu = { sidebarOpen = !sidebarOpen }"))
        assertTrue(root.contains("AnimatedContent(")) // 1.0.104 — Crossfade → AnimatedContent 전환(감속 모션 페이드 폴백)
        assertTrue(root.contains("s.depth >= 2 -> SubPage(s, s.parent"))
        assertTrue(root.contains("else -> TopLevelPage(s, onMenu = { sidebarOpen = !sidebarOpen })"))
        assertTrue(main.contains("fun TopLevelPage("))
        assertTrue(main.contains("CircleButton(Glyph.MENU, onMenu"))
        assertTrue(main.contains("BackHandler(enabled = screen.depth >= 2 || screen != Screen.HOME"))
        // 넓은 화면에서는 선택해도 사이드바를 닫지 않는다 (좁은 화면에서만 closeIfNarrow)
        assertTrue(root.contains("val closeIfNarrow: () -> Unit = { if (!wide) sidebarOpen = false }"))
        assertTrue(root.contains("activeScreen = screen"))
        // spring 모션 (1.0.111 — Apple 감쇠 스프링으로 통일)
        assertTrue(main.contains("NexusMotion.appleSpring"))
        assertTrue(main.contains("NexusMotion.AppleEase") || main.contains("NexusMotion.springSnappy"))

        // HomeScreen 안의 플로팅 드로어 구조 제거
        val home = homeSrc()
        assertFalse(home.contains("drawerOpen"))
        assertFalse(home.contains("drawerOffset"))
        assertFalse(home.contains("drawerWidth"))
        assertFalse(home.contains("onOpen = { target -> openWorkspace(target) }"))
        // ChatSidebar 정의는 HomeScreen 에 남지만 HomeScreen 본문에서 호출하지 않는다
        assertEquals("ChatSidebar( 는 함수 정의에서만 나타나야 한다", home.indexOf("fun ChatSidebar(") + 4, home.indexOf("ChatSidebar("))
    }

    // ─────────── 5. 버전 38 ───────────

    @Test fun versionBumpedTo138() {
        // 1.0.39 — 현재 버전은 39 라 README 이력과 "38 이상"만 확인한다 (계획에 따라 완화)
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertTrue("versionCode 는 38 이상이어야 합니다", code >= 38)
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.38"))
        assertTrue(readme.contains("## NOX 1.0.37"))
    }
}
