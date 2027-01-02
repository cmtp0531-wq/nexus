package com.nexus.agent

import com.nexus.agent.agent.AgentState
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.LabelMatcher
import com.nexus.agent.agent.QuickCommands
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.StreamText
import com.nexus.agent.agent.ThoughtPolicy
import com.nexus.agent.agent.WritingCheck
import com.nexus.agent.data.ChatSession
import com.nexus.agent.data.ChatTitle
import com.nexus.agent.data.SessionCodec
import com.nexus.agent.data.StepLog
import com.nexus.agent.ui.Greetings
import com.nexus.agent.ui.ReplyTyping
import com.nexus.agent.ui.VoiceFeedbackToggle
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.53 —
 * ① 음성 읽기 ON/OFF 원터치 토글 (HomeScreen TopBar · settings.voiceFeedback "off" ↔ "final" · 끌 때 speaker.stop())
 * ② 음성 OFF 시 GPT급 초고속 타이핑 (10ms · 문장 크기 비례 청크 · 0.2~0.35초 완성)
 * ③ 스트리밍 완료 후 말풍선 재타이핑 제거 (ChatItem.streamed · 이미 나온 글자는 0부터 다시 치지 않는다)
 * ④ 사고과정은 복잡한 작업(코딩·깊게 생각하기·자료조사·화면 조작·다단계 도구)만 표시
 * ⑤ 채팅 제목을 AI 가 요지로 10~18자 생성 (1회 갱신 · 사용자 수정 보호 · 실패 시 기존 요약 유지)
 * ⑥ 버전 53
 */
class Version153Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun historySrc() = src("src/main/java/com/nexus/agent/data/HistoryStore.kt")
    private fun iconsSrc() = src("src/main/java/com/nexus/agent/ui/Icons.kt")

    // ─────────── ① 음성 읽기 원터치 토글 ───────────

    @Test fun voiceToggleSwitchesOffAndFinalInOneTap() {
        // "off" ↔ "final" 원터치 토글
        assertTrue(VoiceFeedbackToggle.isOn("final"))
        assertTrue(VoiceFeedbackToggle.isOn("progress"))
        assertFalse(VoiceFeedbackToggle.isOn("off"))
        assertEquals("final", VoiceFeedbackToggle.next("off"))
        assertEquals("off", VoiceFeedbackToggle.next("final"))
        assertEquals("off", VoiceFeedbackToggle.next("progress"))
        assertEquals("off", VoiceFeedbackToggle.OFF)
        assertEquals("final", VoiceFeedbackToggle.ON)

        // HomeScreen 상단 바: 스피커 아이콘 버튼 + 끌 때 즉시 speaker.stop()
        val h = homeSrc()
        assertTrue(h.contains("Glyph.SOUND"))
        assertTrue(h.contains("Glyph.SOUND_OFF"))
        assertTrue(h.contains("VoiceFeedbackToggle.next(app.settings.voiceFeedback)"))
        assertTrue(h.contains("app.settings.voiceFeedback = VoiceFeedbackToggle.next(app.settings.voiceFeedback)"))
        assertTrue(h.contains("if (nowOn) app.speaker.stop()"))
        assertTrue(h.contains("val voiceOn = remember(voiceVer) { VoiceFeedbackToggle.isOn(app.settings.voiceFeedback) }"))
        // 스트리밍 말풍선도 음성 OFF 면 음성 대기 없이 즉시 표시
        assertTrue(h.contains("val voiceOn = state.streamVoice && (appCtx?.settings?.voiceFeedback != \"off\")"))

        // 아이콘: SOUND / SOUND_OFF 그리기
        val ic = iconsSrc()
        assertTrue(ic.contains("SOUND, SOUND_OFF"))
        assertTrue(ic.contains("Glyph.SOUND ->"))
        assertTrue(ic.contains("Glyph.SOUND_OFF ->"))
    }

    // ─────────── ② 음성 OFF GPT급 초고속 타이핑 ───────────

    @Test fun voiceOffUsesGptSpeedChunkTyping() {
        // 기존 2000타(30ms) 상수는 유지하고, 음성 OFF 전용 초고속 상수를 따로 둔다
        assertEquals(30L, Greetings.REPLY_TYPING_INTERVAL_MS)
        assertEquals(10L, Greetings.REPLY_TYPING_FAST_INTERVAL_MS)
        assertTrue(ReplyTyping.FAST_INTERVAL_MS in 8L..12L)

        // 문장 크기 비례 청크 maxOf(8, 길이 / 16)
        assertEquals(8, ReplyTyping.fastChunk(0))
        assertEquals(8, ReplyTyping.fastChunk(40))
        assertEquals(12, ReplyTyping.fastChunk(200))
        assertEquals(62, ReplyTyping.fastChunk(1000))
        assertTrue(ReplyTyping.fastChunk(3000) > ReplyTyping.fastChunk(300))

        // 0.2~0.35초 안에 쫙 완성
        for (len in listOf(40, 100, 300, 1000, 3000)) {
            val ms = ReplyTyping.fastDurationMs(len)
            assertTrue("len=$len ms=$ms", ms in 20L..350L)
        }
        assertEquals(0L, ReplyTyping.fastDurationMs(0))
        assertEquals(10, ReplyTyping.fastTicks(100, 10))

        // HomeScreen: 음성 꺼짐 분기에서 청크 초고속 타이핑 사용
        val h = homeSrc()
        assertTrue(h.contains("ReplyTyping.fastChunk(displaySource.length)"))
        assertTrue(h.contains("delay(Greetings.REPLY_TYPING_FAST_INTERVAL_MS)"))
        assertTrue(h.contains("typedChars = monotonicTyped(typedChars, typedChars + chunk, displaySource.length)"))
        // 음성이 켜져 있는 타임아웃 폴백은 기존 30ms 경로 유지
        assertTrue(h.contains("delay(Greetings.REPLY_TYPING_INTERVAL_MS)"))
    }

    // ─────────── ③ 스트리밍 완료 후 재타이핑 제거 ───────────

    @Test fun streamedReplyIsNotRetypedInBubble() {
        // 이미 스트리밍으로 화면에 출력된 응답: 음성 OFF 또는 스피커 종료 후 → 즉시 전체
        assertTrue(ReplyTyping.instant(alreadyStreamed = true, voiceOn = false, speechEnded = false))
        assertTrue(ReplyTyping.instant(alreadyStreamed = true, voiceOn = true, speechEnded = true))
        // 1.0.80 — 스트리밍으로 이미 화면에 보인 답변은 음성이 켜져 있어도 즉시 완성 고정 (다시 지우고 타자 치기 금지)
        assertTrue(ReplyTyping.instant(alreadyStreamed = true, voiceOn = true, speechEnded = false))
        // 스트리밍을 거치지 않은 답 → 기존처럼 타자 모션
        assertFalse(ReplyTyping.instant(alreadyStreamed = false, voiceOn = false, speechEnded = false))

        // 첫 프레임 글자 수: 0부터 다시 타이핑하지 않는다
        assertEquals(100, ReplyTyping.initialChars(false, 100, true, false, false, true, 0))
        assertEquals(100, ReplyTyping.initialChars(true, 100, true, false, false, false, 0))
        assertEquals(100, ReplyTyping.initialChars(true, 100, true, true, false, true, 0))
        // 1.0.80 — 스트리밍 완료 답변은 말하는 중이어도 첫 프레임부터 전체 표시
        assertEquals(100, ReplyTyping.initialChars(true, 100, true, true, true, false, 40))
        assertEquals(0, ReplyTyping.initialChars(true, 100, false, true, false, false, 0))
        assertEquals(0, ReplyTyping.initialChars(true, 100, false, false, false, false, 0))
        // 매핑 위치가 길이를 넘어도 안전
        assertEquals(100, ReplyTyping.initialChars(true, 100, true, true, true, false, 250))

        // ChatItem.streamed 기본 false · 스트리밍 응답만 true
        assertFalse(ChatItem(Role.NEXUS, "안녕").streamed)
        assertTrue(ChatItem(Role.NEXUS, "안녕", streamed = true).streamed)

        // AgentEngine: 스트리밍 조각이 실제로 나간 경우 streamed=true 를 최종 ChatItem 까지 전달
        val e = engineSrc()
        assertTrue(e.contains("val streamed: Boolean = false,"))
        assertTrue(e.contains("StreamedReply(reply, raw.toString(), raw.isNotEmpty())"))
        assertTrue(e.contains("StreamedReply(whole, whole.text, whole.text.isNotBlank())"))
        assertTrue(e.contains("replyStreamed = streamed?.streamed == true"))
        assertTrue(e.contains("replyStreamed = learnStream?.streamed == true"))
        assertTrue(e.contains("replyStreamed = writeStream.streamed"))
        assertTrue(e.contains("replyStreamed = webStream.streamed"))
        assertTrue(e.contains("streamed = replyStreamed"))
        assertTrue(e.contains("sources = sources, streamed = streamed, thinkingFailed = status != \"done\", writingBox = writingBox)"))
        assertTrue(e.contains("sources = if (last) sources else emptyList(), streamed = streamed, thinkingFailed = status != \"done\", writingBox = writingBox)"))

        // Speaker: 발화 종료 시각(speechEndedAt)으로 "이미 다 읽고 끝났다"를 구분
        val sp = speakerSrc()
        assertTrue(sp.contains("val speechEndedAt: StateFlow<Long> = _speechEndedAt"))
        assertTrue(sp.contains("_speechEndedAt.value = System.currentTimeMillis()"))

        // HomeScreen Bubble: 즉시 완성 + finishedTyping 즉시 등록 + 말한 위치부터 이어 표시
        val h = homeSrc()
        assertTrue(h.contains("val alreadyShown = ReplyTyping.instant(item.streamed, voiceFeedbackOn, speechEnded)"))
        assertTrue(h.contains("val typingEligible = plainTypingEligible && !alreadyTyped"))
        assertTrue(h.contains("ReplyTyping.initialChars("))
        assertTrue(h.contains("if (item.streamed || !freshReply) finishedTyping.add(typingKey)"))
        assertTrue(h.contains("spk.speechEndedAt.value >= item.time"))
        assertTrue(h.contains("val speechEnded = (bubbleSpeaker?.speechEndedAt?.value ?: 0L) >= item.time"))
    }

    // ─────────── ④ 사고과정은 복잡한 작업만 ───────────

    @Test
    fun thoughtProcessShowsOnlyForComplexTasks() {
        // 단순 대화: 아무것도 없으면 숨김
        assertFalse(ThoughtPolicy.shouldShow())
        assertFalse(ThoughtPolicy.shouldShow(thought = "생각 중…"))
        // 형식적인 한 줄 안내뿐인 경우도 사고과정 아님
        assertTrue(ThoughtPolicy.isFormalHint("생각 중…"))
        assertTrue(ThoughtPolicy.isFormalHint("작업 중"))
        assertTrue(ThoughtPolicy.isFormalHint("  "))
        assertFalse(ThoughtPolicy.isFormalHint("검색 결과에서 공식 문서를 먼저 확인한다"))
        assertFalse(ThoughtPolicy.shouldShow(steps = 1, thought = "생각 중…"))

        // 단순 대화 상태 (requestSummary·thought 가 남아 있어도) → 숨김
        val simple = AgentState(
            running = false, chatting = false, status = "완료", lastStatus = "done",
            requestSummary = "아니 어제 말한 파이썬으로 웹 크롤러 만드는 거 어떻게 짜?",
            thought = "생각 중…", progress = "",
        )
        assertFalse(ThoughtPolicy.fromState(simple))
        // 글쓰기·학습처럼 한 번의 답으로 끝나는 턴도 숨김
        assertFalse(ThoughtPolicy.fromState(AgentState(chatting = false, requestSummary = "독후감 써줘", steps = emptyList())))

        // 복잡한 작업: 코딩 · 깊게 생각하기 · 자료조사 · 화면 조작 → 표시
        assertTrue(ThoughtPolicy.fromState(AgentState(coding = true)))
        assertTrue(ThoughtPolicy.fromState(AgentState(deepThink = true)))
        assertTrue(ThoughtPolicy.fromState(AgentState(research = true)))
        assertTrue(ThoughtPolicy.fromState(AgentState(screenControl = true)))
        // 다단계 도구 실행(단계 2개 이상) → 표시
        val toolSteps = listOf(
            StepLog(1, "생각 중…", "click", "{}", "열림", "m", 10, true),
            StepLog(2, "생각 중…", "type", "{}", "입력", "m", 10, true),
        )
        assertTrue(ThoughtPolicy.fromState(AgentState(steps = toolSteps)))
        // 단계 1개라도 실제 추론이 있으면 표시
        val realStep = listOf(StepLog(1, "설정 화면에서 계정 메뉴를 연다", "click", "{}", "열림", "m", 10, true))
        assertTrue(ThoughtPolicy.fromState(AgentState(steps = realStep)))

        // HomeScreen: 사고과정 카드는 ThoughtPolicy 를 통과할 때만 보인다
        val h = homeSrc()
        assertTrue(h.contains("val showThought = ThoughtPolicy.fromState(state)"))
        assertTrue(h.contains("val showTaskCard = showThought && (showDepth || showCoding || state.research || state.screenControl ||"))

        // AgentEngine: 복잡한 작업 플래그 설정 + 단순 대화는 끝날 때 사고과정 필드 비움
        val e = engineSrc()
        assertTrue(e.contains("set { it.copy(research = true) }"))
        assertTrue(e.contains("set { it.copy(screenControl = true) }"))
        assertTrue(e.contains("set { it.copy(coding = true) }"))
        assertTrue(e.contains("val research: Boolean = false,"))
        assertTrue(e.contains("val screenControl: Boolean = false,"))
        assertTrue(e.contains("val complex = ThoughtPolicy.fromState(it)"))
        assertTrue(e.contains("thought = if (complex) it.thought else \"\""))
        assertTrue(e.contains("requestSummary = if (complex) it.requestSummary else \"\""))
        assertTrue(e.contains("steps = if (complex) it.steps else emptyList()"))
    }

    // ─────────── ⑤ AI 가 요지로 채팅 제목 생성 ───────────

    @Test
    fun aiTitleSummarizesFirstTurnOnceAndRespectsUserEdit() {
        // 정제: 따옴표·접두어·마침표·줄바꿈 제거
        assertEquals("파이썬 웹 크롤러 제작", ChatTitle.sanitize("\"제목: 파이썬 웹 크롤러 제작.\""))
        assertEquals("날씨와 미세먼지 확인", ChatTitle.sanitize("제목: 날씨와 미세먼지 확인"))
        assertEquals("파이썬 웹 크롤러 제작", ChatTitle.sanitize("파이썬 웹 크롤러 제작\n두 번째 줄 설명"))
        assertEquals("", ChatTitle.sanitize("  ...  "))
        assertEquals("", ChatTitle.sanitize(""))
        assertEquals(ChatTitle.MAX_CHARS, ChatTitle.sanitize("가".repeat(40)).length)
        assertTrue(ChatTitle.MAX_CHARS in 10..18)
        // 모델에 넘기는 글: 첫 질문 + 첫 답변 + 10~18자 지시
        val prompt = ChatTitle.user("아니 어제 말한 파이썬으로 웹 크롤러 만드는 거 어떻게 짜?", "파일을 읽고 파싱하는 코드를 만들어 줘")
        assertTrue(prompt.contains("파이썬으로 웹 크롤러"))
        assertTrue(prompt.contains("파일을 읽고"))
        assertTrue(ChatTitle.system().contains("10~18자"))

        // 자동 제목인 방은 1회만 갱신하고, 그 뒤엔 다시 덮어쓰지 않는다
        val fresh = ChatSession(7L, "아니 어제 말한 파이썬으로 웹 크롤러 만드는 거 어떻게 짜?", emptyList(), 1L, 2L)
        assertTrue(fresh.autoTitle)
        val titled = ChatTitle.applyTo(fresh, "\"파이썬 웹 크롤러 제작.\"")
        assertNotNull(titled)
        assertEquals("파이썬 웹 크롤러 제작", titled!!.title)
        assertFalse(titled.autoTitle)
        assertNull("이미 AI 제목이 붙은 방은 다시 갱신하지 않는다", ChatTitle.applyTo(titled, "다른 제목"))

        // 사용자가 직접 바꾼 방(autoTitle=false)은 절대 덮어쓰지 않는다
        val userEdited = fresh.copy(id = 8L, title = "내가 정한 제목", autoTitle = false)
        assertNull(ChatTitle.applyTo(userEdited, "파이썬 웹 크롤러 제작"))
        // 제목이 비어 못 쓰면 기존 제목 유지 (null → 변경 없음)
        assertNull(ChatTitle.applyTo(fresh, "  ...  "))

        // autoTitle 직렬화: false 는 저장·복원되고 기본은 true
        val encoded = SessionCodec.encode(listOf(userEdited, fresh))
        val decoded = SessionCodec.decode(encoded)
        assertFalse(decoded.first { it.id == 8L }.autoTitle)
        assertTrue(decoded.first { it.id == 7L }.autoTitle)

        // AgentEngine: 첫 답변 뒤 비동기로 가장 빠른 경량 AI 에게 요청 → applyAutoTitle
        val e = engineSrc()
        assertTrue(e.contains("ChatTitle.system()"))
        assertTrue(e.contains("ChatTitle.user(firstUser, answerHead)"))
        assertTrue(e.contains("if (!cur.autoTitle) return"))
        assertTrue(e.contains("if (msgs.count { it.role == Role.USER } != 1) return"))
        assertTrue(e.contains("app.sessionStore.applyAutoTitle(sid, title)"))
        assertTrue(e.contains("domain = TaskDomain.FAST"))
        assertTrue(e.contains("scheduleAiTitle(display)"))
        assertTrue(e.contains("app.appScope.launch(Dispatchers.IO)"))
        // 실패·오프라인이면 그냥 끝나 기존 첫 프롬프트 요약 제목이 남는다
        assertTrue(e.contains("if (app.router.isOffline()) return@runCatching"))

        // 저장소: 자동 제목 적용 · 사용자 직접 제목 수정 API
        val h = historySrc()
        assertTrue(h.contains("fun applyAutoTitle(id: Long, aiTitle: String): Boolean"))
        assertTrue(h.contains("fun renameByUser(id: Long, newTitle: String): ChatSession?"))
        assertTrue(h.contains("val autoTitle: Boolean = true"))
        assertTrue(h.contains(".also { o -> if (!autoTitle) o.put(\"autoTitle\", false) }"))
        assertTrue(h.contains("autoTitle = o.optBoolean(\"autoTitle\", true)"))
    }

    // ─────────── ⑦ zip 1.0.52 에서 선별 이식한 로직 ───────────

    @Test fun portedZipModulesWorkWithoutBreakingBase() {
        // QuickCommands — AI 없이 0초에 실행하는 태블릿 명령 (볼륨·재생·손전등·스크린샷·잠금·앱 검색 등)
        assertTrue(QuickCommands.match("볼륨 올려") is QuickCommands.Cmd.Volume)
        assertEquals(0, (QuickCommands.match("음소거 해") as QuickCommands.Cmd.Volume).percent)
        assertTrue(QuickCommands.match("손전등 켜") is QuickCommands.Cmd.Torch)
        assertEquals(QuickCommands.Global.SCREENSHOT, (QuickCommands.match("스크린샷 찍어") as QuickCommands.Cmd.Press).what)
        assertEquals(QuickCommands.Media.PAUSE, (QuickCommands.match("음악 멈춰") as QuickCommands.Cmd.Playback).what)
        assertEquals(QuickCommands.Site.YOUTUBE, (QuickCommands.match("유튜브에서 이무진 노래 찾아") as QuickCommands.Cmd.Search).site)
        assertTrue((QuickCommands.match("맨 아래로 스크롤해") as QuickCommands.Cmd.Scroll).toEnd)
        assertTrue(QuickCommands.match("홈으로") is QuickCommands.Cmd.Press)
        // 위험한 버튼(결제·삭제·전송 등)은 글자만 보고 바로 누르지 않는다 → AI 가 화면을 확인하고 누른다
        assertNull(QuickCommands.match("결제 버튼 눌러"))
        // LabelMatcher — 글자로 화면 요소 찾기 (정확히 같은 것 우선)
        val items = listOf(
            LabelMatcher.Item(0, "확인하지 않기", "", true),
            LabelMatcher.Item(1, "확인", "", true),
            LabelMatcher.Item(2, "취소", "", true),
        )
        assertEquals(1, LabelMatcher.best("확인", items)?.index)
        // QuickDevice·ScreenActions 실행기와 엔진 연결
        val e = engineSrc()
        assertTrue(e.contains("QuickCommands.match(goal)?.let { cmd ->"))
        assertTrue(e.contains("QuickDevice(svc0 ?: app, svc0).run(cmd)"))
        assertTrue(src("src/main/java/com/nexus/agent/agent/QuickDevice.kt").contains("object ScreenActions"))

        // StreamText — 쓰는 동안 닫히지 않은 코드·위젯·표는 접어 두고 만드는 중인 것만 알린다
        val codeView = StreamText.view("설명\n```html\n<div>예시</div>\n")
        assertTrue(codeView.pending.startsWith("코드 쓰는 중"))
        assertFalse(codeView.text.contains("```"))
        val widgetView = StreamText.view("앞부분\n{chart:bar}가:1 | 나:2")
        assertTrue(widgetView.pending.contains("도표"))
        assertFalse(widgetView.text.contains("{chart"))
        assertEquals("완성된 답입니다.", StreamText.view("완성된 답입니다.").text)
        assertTrue(homeSrc().contains("StreamText.view(state.streamText)"))

        // WritingCheck — 앱이 직접 글자 수·나이스 바이트를 재고 상투어·반복을 찾는다
        assertEquals(500, WritingCheck.parseLimit("독후감 500자 이내로 써줘")!!.target)
        assertEquals(WritingCheck.Unit.CHARS, WritingCheck.parseLimit("독후감 500자 이내로 써줘")!!.unit)
        assertEquals(WritingCheck.Unit.BYTES, WritingCheck.parseLimit("1000바이트로 맞춰줘")!!.unit)
        assertEquals(3, WritingCheck.measure("가나다", WritingCheck.Unit.CHARS))
        assertEquals(9, WritingCheck.measure("가나다", WritingCheck.Unit.BYTES))
        assertEquals(8, WritingCheck.measure("가\n나", WritingCheck.Unit.BYTES)) // 한글 3+3, 줄바꿈 2
        assertEquals("본문입니다", WritingCheck.bodyOf("{boxstart:제목}\n본문입니다\n{boxend}"))
        val cliche = "결론적으로 좋다. 요약하자면 좋다. 다양한 측면에서 중요하다. "
        assertTrue(WritingCheck.lint(cliche).isNotEmpty())
        val strict = WritingCheck.parseLimit("100자 이내로 써줘")!!
        val longBody = "가나다라마바사. ".repeat(20)
        val trimmed = WritingCheck.trimTo(longBody, strict)
        assertTrue(WritingCheck.measure(trimmed, strict.unit) <= strict.max)
        // 글쓰기 경로에서 실측 검사·다듬기를 호출한다
        assertTrue(e.contains("WritingCheck.parseLimit(goal)"))
        assertTrue(e.contains("polishWriting(goal, clean, WritingCheck.parseLimit(goal), startedAt)"))
    }

    // ─────────── ⑥ 버전 53 ───────────

    @Test fun versionIs153() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=126"))
        assertTrue(props.contains("versionName=1.0.126"))
        assertTrue(File(root, "README.md").readText().contains("## NOX 1.0.53"))
    }
}
