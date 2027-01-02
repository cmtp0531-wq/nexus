package com.nexus.agent

import com.nexus.agent.agent.AgentState
import com.nexus.agent.agent.ChatItem
import com.nexus.agent.agent.CodingFlow
import com.nexus.agent.agent.InlineCommandParser
import com.nexus.agent.agent.LockUnlockCommand
import com.nexus.agent.agent.Role
import com.nexus.agent.agent.SkillCategory
import com.nexus.agent.agent.SkillRegistry
import com.nexus.agent.agent.SkillRuntime
import com.nexus.agent.agent.WebAnswer
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.IntentRouter
import com.nexus.agent.data.DeviceInfo
import com.nexus.agent.data.RemoteRoute
import com.nexus.agent.data.RemoteRouter
import com.nexus.agent.ui.Greetings
import com.nexus.agent.ui.ReplyTyping
import com.nexus.agent.voice.AlwaysOnVoiceService
import com.nexus.agent.voice.BargeInGate
import com.nexus.agent.voice.CaptionPhase
import com.nexus.agent.voice.CaptionState
import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.LiveSpeech
import com.nexus.agent.voice.SpeechTuning
import com.nexus.agent.voice.VoiceTaskResultQueue
import com.nexus.agent.voice.VoiceTracks
import com.nexus.agent.voice.VoiceTuning
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.80
 * ① 인라인 3중 괄호 명령 태그 `({({({...})})})` — 파서·즉시 실행·프롬프트·TTS 제거
 * ② 음성-대본 실시간 동기화(소리 시작 전 대본 금지 · 타자 치듯 출력) + 재타이핑 방지 + TTS 1.2초 타임아웃·3분 쿨다운
 * ③ 통화 UI 모노크롬 그레이(얼굴만 · 투명 회색 라운드 스크롤 대본 · 안 잘림)
 * ④ 음성인식 상수(1250/900/1200/140/65) · 잠금해제 패스트패스 · FAST AI 라우터 · CodingFlow · Barge-in · 2-트랙 · 사고 과정
 * ⑤ 스킬 216개(신규 106개) · 버전 80 / 1.0.80
 */
class Version180Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① 인라인 명령 태그 ───────────

    @Test
    fun inlineCommandParserExtractsCommandsAndStripsTags() {
        val text = "설정 열어줄게. ({({({open 설정})})}) 볼륨도 올려. ({({({volume up})})})"
        val tags = InlineCommandParser.extractTags(text)
        assertEquals(2, tags.size)
        assertEquals("open 설정", tags[0].body.trim())
        assertEquals(InlineCommandParser.Command.OpenSettings, tags[0].command)
        val appTag = InlineCommandParser.extractTags("({({({open 유튜브})})})")[0]
        assertEquals("유튜브", (appTag.command as InlineCommandParser.Command.OpenApp).name)
        assertTrue(tags[1].command is InlineCommandParser.Command.Volume)

        val stripped = InlineCommandParser.stripTags(text)
        assertFalse(stripped.contains("({"))
        assertFalse(stripped.contains("})})})"))
        assertTrue(stripped.contains("설정 열어줄게."))
        assertTrue(stripped.contains("볼륨도 올려."))

        // 스트리밍 중 미완성 꼬리(({(, ({(, ({({(…)도 자막에서 완전히 지운다
        assertFalse(InlineCommandParser.stripTags("설정 열어줄게. ({({({op").contains("({"))
        assertFalse(InlineCommandParser.stripTags("열어줄게 ({({(").contains("({"))
        assertFalse(InlineCommandParser.stripTags("열어줄게 ({(open").contains("({"))
        assertEquals("안녕", InlineCommandParser.stripTags("안녕"))
    }

    @Test
    fun inlineCommandParserSupportsEveryCommandKind() {
        fun cmd(raw: String): InlineCommandParser.Command? = InlineCommandParser.parse(raw)
        assertEquals(InlineCommandParser.Command.OpenSettings, cmd("open 설정"))
        assertTrue(cmd("open 유튜브") is InlineCommandParser.Command.OpenApp)
        assertTrue(cmd("open_url https://example.com") is InlineCommandParser.Command.OpenUrl)
        assertTrue(cmd("tap 검색") is InlineCommandParser.Command.Tap)
        assertTrue(cmd("type 안녕") is InlineCommandParser.Command.Type)
        assertEquals(InlineCommandParser.Command.Back, cmd("back"))
        assertEquals(InlineCommandParser.Command.Home, cmd("home"))
        assertEquals(InlineCommandParser.Command.OpenSettings, cmd("settings"))
        assertEquals(InlineCommandParser.Command.Screenshot, cmd("screenshot"))
        assertEquals(InlineCommandParser.Command.Unlock, cmd("unlock"))
        val scroll = cmd("scroll down 2") as InlineCommandParser.Command.Scroll
        assertEquals("down", scroll.direction); assertEquals(2, scroll.times)
        val vol = cmd("volume 40") as InlineCommandParser.Command.Volume
        assertEquals(40, vol.percent)
        val alarm = cmd("alarm 7 30") as InlineCommandParser.Command.Alarm
        assertEquals(7, alarm.hour); assertEquals(30, alarm.minute)
        assertEquals(300, (cmd("timer 300") as InlineCommandParser.Command.Timer).seconds)
        val search = cmd("search 유튜브 고양이") as InlineCommandParser.Command.Search
        assertEquals("youtube", search.site); assertEquals("고양이", search.query)
        assertEquals(null, cmd("이건 그냥 문장입니다"))

        // 프롬프트 지침 · TTS 제거
        val prompt = mainSrc("agent/Prompt.kt")
        assertTrue(prompt.contains("fun inlineCommandInstruction()"))
        assertTrue(prompt.contains("({({({open 대상})})})"))
        assertTrue(prompt.contains("fun voiceTracksInstruction()"))
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("Prompt.inlineCommandInstruction()"))
        assertTrue(engine.contains("private fun launchInlineCommands(raw: String, executed: MutableSet<String>)"))
        assertTrue(engine.contains("launchInlineCommands(full, executedInline)"))
        assertTrue(engine.contains("InlineCommandParser.stripTags(clean)"))
        val speaker = mainSrc("voice/Speaker.kt")
        assertTrue(speaker.contains("InlineCommandParser.stripTags(text)"))
        assertTrue(speaker.contains("VoiceTuning.streamSpeechForVoice(InlineCommandParser.stripTags(raw))"))
    }

    // ─────────── ② 음성-대본 실시간 동기화 ───────────

    @Test
    fun captionSyncsWithActualSpeechAndNeverAppearsBeforeAudio() {
        val answer = "오늘 날씨는 아주 맑고 기분이 좋아요"
        // 소리 시작 전(spoken=0)에는 대본을 먼저 띄우지 않는다
        assertEquals("", ContinuousVoiceFlow.visibleCaption(answer, 0, 20, voiceSync = true))
        // 소리가 나온 만큼만 보여 준다
        val partial = ContinuousVoiceFlow.visibleCaption(answer, 6, 20, voiceSync = true)
        assertTrue(partial.isNotEmpty())
        assertTrue(partial.length < answer.length)
        assertTrue(answer.startsWith(partial))
        // 발화가 끝나면 전체
        assertEquals(answer, ContinuousVoiceFlow.visibleCaption(answer, 20, 20, voiceSync = true))
        // 음성이 꺼져 있으면 기다리지 않고 전체
        assertEquals(answer, ContinuousVoiceFlow.visibleCaption(answer, 0, 20, voiceSync = false))
        // 인라인 명령 태그는 자막에서 제거
        assertEquals("설정 열어줄게.", ContinuousVoiceFlow.visibleCaption("설정 열어줄게. ({({({open 설정})})})", 20, 20, voiceSync = true))

        // onSpeakingProgress: SPEAKING 상태에서 spoken 만큼 타자 치듯 채운다
        val st = CaptionState(phase = CaptionPhase.SPEAKING, userText = "날씨")
        assertEquals("", ContinuousVoiceFlow.onSpeakingProgress(st, answer, 0, 20, voiceSync = true).noxText)
        val mid = ContinuousVoiceFlow.onSpeakingProgress(st, answer, 8, 20, voiceSync = true)
        assertEquals(CaptionPhase.SPEAKING, mid.phase)
        assertTrue(mid.noxText.isNotEmpty() && mid.noxText.length < answer.length)
        assertEquals(answer, ContinuousVoiceFlow.onSpeakingProgress(st, answer, 20, 20, voiceSync = true).noxText)

        // LiveSpeech.visibleText 와 같은 원칙 (speechStartedAt 전에는 빈 문자열)
        assertEquals("", LiveSpeech.visibleText(answer, voiceSync = true, speechStartedAt = 0L, now = 99_999L))
        assertEquals(answer, LiveSpeech.visibleText(answer, voiceSync = false, speechStartedAt = 0L, now = 0L))

        val speaker = mainSrc("voice/Speaker.kt")
        assertTrue(speaker.contains("val isAudioActuallyPlaying: Boolean"))
        assertTrue(speaker.contains("val speechProgress: Float"))
        assertTrue(speaker.contains("private class LiveAudio("))
        assertTrue(speaker.contains("val pcmText: String? = null"))
        assertTrue(speaker.contains("liveDoneChars += item.chars"))
        assertTrue(speaker.contains("playChunkChars = item.chars"))

        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("private suspend fun awaitSpeechSynced(app: NexusApp, reply: AgentReply): Boolean"))
        assertTrue(svc.contains("ContinuousVoiceFlow.onSpeakingProgress("))
        // 소리 시작 전에는 onStreaming 으로 대본을 먼저 띄우지 않는다 (음성 꺼짐일 때만)
        assertTrue(svc.contains("if (!silent && app.settings.voiceFeedback == \"off\") {"))
        val live = mainSrc("ui/LiveCallScreen.kt")
        assertTrue(live.contains("LiveSpeech.visibleBySpoken(fullAnswer, spokenChars, speechTotalChars)"))
        assertTrue(live.contains("speechStartedAt <= 0L || speechTotalChars <= 0 -> \"\""))
    }

    // ─────────── ③ 회색 통화 UI · 스크롤 대본 ───────────

    @Test
    fun callUiIsMonochromeGreyWithScrollableTranscript() {
        val live = mainSrc("ui/LiveCallScreen.kt")
        // 파란색·시안색 제거
        assertFalse(live.contains("NexusColors.Cyan"))
        assertFalse(live.contains("NexusColors.Mist"))
        assertFalse(live.contains("NexusColors.Amber"))
        assertFalse(live.contains("NexusColors.Green"))
        assertFalse(live.contains("NexusColors.Red"))
        assertTrue(live.contains("private val CallBg = Color(0xFF121214)"))
        assertTrue(live.contains("private val CallSurface = Color(0xFF27272A)"))
        assertTrue(live.contains("private val CallSurfaceHi = Color(0xFF3F3F46)"))
        assertTrue(live.contains("private val CallGlow = Color(0xFF71717A)"))
        assertTrue(live.contains("private val CallGlowSoft = Color(0xFFA1A1AA)"))
        assertTrue(live.contains("private val CallText = Color(0xFFF4F4F5)"))
        assertTrue(live.contains("private val CallTextDim = Color(0xFFA1A1AA)"))
        assertTrue(live.contains("private val CallBoxBg = Color(0xFF27272A).copy(alpha = 0.72f)"))
        assertTrue(live.contains("private val CallBoxBorder = Color.White.copy(alpha = 0.10f)"))
        // 카메라 OFF 기본 화면: 얼굴만 (상태 문구·타이머·필터 라벨 제거)
        assertFalse(live.contains("formatCallTime(seconds), color = NexusColors.Text"))
        val offRegion = live.substring(live.indexOf("// 1.0.80 — 카메라 OFF 기본 화면"), live.indexOf("// 1.0.80 — 하단 대본"))
        assertFalse(offRegion.contains("formatCallTime"))
        assertFalse(offRegion.contains("statusLabel"))
        assertFalse(offRegion.contains("filterLabel"))
        assertTrue(live.contains("EmoCharacter("))
        // 하단 대본: 회색 라운드 박스 + 스크롤 (maxLines 제한 제거 → 안 잘림)
        assertTrue(live.contains("RoundedCornerShape(20.dp)"))
        assertTrue(live.contains("verticalScroll(transcriptScroll)"))
        assertTrue(live.contains("heightIn(min = 64.dp, max = 180.dp)"))
        assertTrue(live.contains("transcriptScroll.scrollTo(transcriptScroll.maxValue)"))
        val sub = live.substring(live.indexOf("subtitle,", live.indexOf("// 1.0.80 — 하단 대본")), live.indexOf("if (speakerError.isNotBlank())"))
        assertFalse(sub.contains("maxLines"))
        assertFalse(sub.contains("TextOverflow.Ellipsis"))

        val overlay = mainSrc("voice/FloatingVoiceOverlay.kt")
        assertFalse(overlay.contains("#67E8F9"))
        assertFalse(overlay.contains("#0A0D16"))
        assertFalse(overlay.contains("#94A3B8"))
        assertTrue(overlay.contains("#B827272A"))
        assertTrue(overlay.contains("#33FFFFFF"))
        assertTrue(overlay.contains("#D4D4D8"))
        assertTrue(overlay.contains("#F4F4F5"))
        assertTrue(overlay.contains("#A1A1AA"))
        assertTrue(overlay.contains("class MaxHeightScrollView"))
        assertTrue(overlay.contains("ScrollView(context)"))
        assertTrue(overlay.contains("captionScroll.fullScroll(View.FOCUS_DOWN)"))

        // 대본 글자 수 자름 제거
        assertTrue(ContinuousVoiceFlow.CAPTION_MAX_CHARS >= 1200)
        val flow = mainSrc("voice/ContinuousVoiceFlow.kt")
        assertTrue(flow.contains("const val CAPTION_MAX_CHARS = 1200"))
    }

    // ─────────── ④ 음성인식 상수 ───────────

    @Test
    fun speechRecognitionTuningAndAutoRetry() {
        assertEquals(1250L, SpeechTuning.COMPLETE_SILENCE_MS)
        assertEquals(900L, SpeechTuning.POSSIBLY_COMPLETE_SILENCE_MS)
        assertEquals(1200L, SpeechTuning.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
        assertEquals(140L, SpeechTuning.RETRY_DELAY_MS)
        assertEquals(1250L, AlwaysOnVoiceService.COMMAND_COMPLETE_SILENCE_MS)
        assertEquals(900L, AlwaysOnVoiceService.COMMAND_POSSIBLY_COMPLETE_SILENCE_MS)
        assertEquals(1200L, AlwaysOnVoiceService.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
        assertEquals(140L, AlwaysOnVoiceService.SPEECH_RETRY_DELAY_MS)
        assertEquals(65L, AlwaysOnVoiceService.CALL_START_RELEASE_DELAY_MS)
        assertTrue(AlwaysOnVoiceService.COMMAND_POSSIBLY_COMPLETE_SILENCE_MS < AlwaysOnVoiceService.COMMAND_COMPLETE_SILENCE_MS)

        assertTrue(SpeechTuning.isRetryableError(android.speech.SpeechRecognizer.ERROR_RECOGNIZER_BUSY))
        assertTrue(SpeechTuning.isRetryableError(android.speech.SpeechRecognizer.ERROR_CLIENT))
        assertTrue(SpeechTuning.isRetryableError(android.speech.SpeechRecognizer.ERROR_AUDIO))
        assertFalse(SpeechTuning.isRetryableError(android.speech.SpeechRecognizer.ERROR_NO_MATCH))
        assertFalse(SpeechTuning.isRetryableError(android.speech.SpeechRecognizer.ERROR_SPEECH_TIMEOUT))

        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)"))
        assertTrue(svc.contains("mainHandler.postDelayed({ startOnce() }, SPEECH_RETRY_DELAY_MS)"))
        assertTrue(svc.contains("retryable && !retried && !finished.get()"))
        val si = mainSrc("voice/SpeechInput.kt")
        assertTrue(si.contains("SpeechTuning.isRetryableError(error) && !autoRetried"))
        assertTrue(si.contains("SpeechTuning.RETRY_DELAY_MS"))
        assertTrue(si.contains("SpeechTuning.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS"))
        assertTrue(si.contains("if (SpeechTuning.isFatalBindingError(error)) destroyRecognizer()"))
    }

    // ─────────── ⑤ 잠금해제·원격 매칭·CodingFlow·AI 라우터 ───────────

    @Test
    fun unlockRequestNeverBecomesWebSearchAndRoutesToRemoteDevice() {
        val ask = "휴대폰 잠금해제 해줘"
        assertTrue(LockUnlockCommand.isUnlockCommand(ask))
        assertTrue(RemoteRouter.isDeviceControlRequest(ask))
        // 웹 검색으로 새지 않는다 (예전: SmartThings Find 검색)
        assertFalse(WebAnswer.needsSearch(ask))
        assertFalse(WebAnswer.needsSearch("핸드폰 잠금해제 해줘"))
        // 조사 없이 문장 첫머리 기기명도 지목으로 잡는다
        val now = 1_000_000L
        val phone = DeviceInfo(deviceId = "phone-1", deviceName = "내 휴대폰", online = true, remoteTrusted = true, lastSeen = now, model = "SM-S921N")
        val tablet = DeviceInfo(deviceId = "tab-1", deviceName = "갤럭시 탭", online = true, remoteTrusted = true, lastSeen = now, model = "SM-X820")
        val mention = RemoteRouter.findMention(ask, listOf(phone, tablet))
        assertNotNull(mention)
        assertEquals("phone-1", mention!!.device.deviceId)
        val route = RemoteRouter.resolve(ask, listOf(phone, tablet), myDeviceId = "tab-1", myTrusted = true, now = now)
        assertTrue(route is RemoteRoute.Send)
        assertEquals("phone-1", (route as RemoteRoute.Send).target.deviceId)
        // 미인증이면 웹 검색이 아니라 원격 연결 안내
        val blocked = RemoteRouter.resolve(ask, listOf(phone, tablet), myDeviceId = "tab-1", myTrusted = false, now = now)
        assertTrue(blocked is RemoteRoute.Blocked)
        assertEquals(RemoteRouter.REMOTE_LOCK_GUIDE, (blocked as RemoteRoute.Blocked).reason)
        // 연결된 휴대폰이 없을 때도 같은 안내
        val none = RemoteRouter.resolve(ask, listOf(tablet), myDeviceId = "tab-1", myTrusted = true, now = now)
        assertTrue(none is RemoteRoute.Blocked)
        assertEquals(RemoteRouter.REMOTE_LOCK_GUIDE, (none as RemoteRoute.Blocked).reason)
        // 앞에 추임새가 붙어도 기기 지목으로 잡는다
        assertNotNull(RemoteRouter.findMention("아니 핸드폰 잠금해제하라고 했잖아", listOf(phone, tablet)))

        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("private suspend fun runUnlockFastPath(): String"))
        assertTrue(engine.contains("LockUnlockCommand.isUnlockCommand(goal)"))
        assertTrue(engine.contains("DeviceTools.prepareScreen(app, NexusAccessibilityService.instance, swipe = true, unlockPin = pin)"))
        assertTrue(engine.contains("LockUnlockCommand.UNLOCKED_REPLY"))
        assertTrue(engine.contains("LockUnlockCommand.NO_PIN_GUIDE"))
        val inline = mainSrc("agent/InlineCommandParser.kt")
        assertTrue(inline.contains("object LockUnlockCommand"))
        assertTrue(inline.contains("REMOTE_NOT_CONNECTED_GUIDE"))
    }

    @Test
    fun codingFlowRequiresBuildOrFixIntentAndBlocksComplaints() {
        assertFalse(CodingFlow.isCodingRequest("왜 웹페이지 여는데"))
        assertFalse(CodingFlow.isCodingRequest("이 앱 왜 이렇게 느려"))
        assertFalse(CodingFlow.isCodingRequest("사이트 열지 마"))
        assertFalse(CodingFlow.isCodingRequest("아니 핸드폰 잠금해제하라고 했잖아 왜 웹페이지 여는데"))
        assertFalse(CodingFlow.isCodingRequest("웹페이지"))
        assertFalse(CodingFlow.isCodingRequest("게임"))
        assertTrue(CodingFlow.isCodingRequest("리액트로 계산기 앱 만들어줘"))
        assertTrue(CodingFlow.isCodingRequest("이 html 코드 고쳐줘"))
    }

    @Test
    fun aiRouterDecidesWithContextInsteadOfKeywordProbability() {
        // 0초 정형 명령만 라우터를 건너뛴다
        assertTrue(IntentRouter.isTrivialFastCommand("설정 열어"))
        assertFalse(IntentRouter.needsAiRouting("설정 열어"))
        assertTrue(IntentRouter.isTrivialFastCommand("뒤로 가"))
        // 문맥·항의·복합 문장은 AI 가 판단한다
        assertTrue(IntentRouter.needsAiRouting("아니 핸드폰 잠금해제하라고 했잖아 왜 웹페이지 여는데"))
        assertTrue(IntentRouter.needsAiRouting("그거 다시 찾아줘"))
        assertTrue(IntentRouter.needsAiRouting("오늘 수업 끝나고 뭐하지"))
        assertFalse(IntentRouter.needsAiRouting("안녕"))

        assertEquals(AiRoute.CHAT, IntentRouter.parseRoute("CHAT"))
        assertEquals(AiRoute.REMOTE, IntentRouter.parseRoute("remote"))
        assertEquals(AiRoute.CODING, IntentRouter.parseRoute("Route: CODING"))
        assertEquals(AiRoute.SEARCH, IntentRouter.parseRoute("검색"))
        assertEquals(AiRoute.DEVICE, IntentRouter.parseRoute("DEVICE"))
        assertEquals(AiRoute.SCHEDULE, IntentRouter.parseRoute("SCHEDULE"))
        assertEquals(AiRoute.OPEN, IntentRouter.parseRoute("OPEN"))
        assertEquals(null, IntentRouter.parseRoute(""))
        assertEquals(null, IntentRouter.parseRoute("I am not sure what you mean by that at all"))

        val sys = IntentRouter.systemPrompt()
        assertTrue(sys.contains("CHAT"))
        assertTrue(sys.contains("REMOTE"))
        assertTrue(sys.contains("never choose CODING") || sys.contains("ONLY choose CODING") || sys.contains("NEVER CODING"))
        val up = IntentRouter.userPrompt("그거 다시 해줘", listOf("사용자" to "휴대폰 잠금해제", "노엑스" to "잠금을 해제했어요."))
        assertTrue(up.contains("Previous conversation"))
        assertTrue(up.contains("Current user message: 그거 다시 해줘"))
        assertTrue(IntentRouter.thoughtFor(AiRoute.REMOTE, "휴대폰 잠금해제").contains("원격"))
        // 폴백: 잠금해제는 원격/기기, 항의 문장은 대화
        assertEquals(AiRoute.REMOTE, IntentRouter.fallbackRoute("휴대폰 잠금해제 해줘"))
        assertEquals(AiRoute.DEVICE, IntentRouter.fallbackRoute("잠금해제 해줘"))
        assertEquals(AiRoute.CHAT, IntentRouter.fallbackRoute("왜 웹페이지 여는데"))

        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("private suspend fun runAiRoute(goal: String, conversation: String)"))
        assertTrue(engine.contains("IntentRouter.needsAiRouting(goal)"))
        // 1.0.115 — 통합 FAST 디스패처(JSON 1회 호출)로 대체: IntentRouter.systemPrompt/parseRoute 대신 FastDispatcher 사용
        assertTrue(engine.contains("FastDispatcher.parse(raw)"))
        assertTrue(engine.contains("FastDispatcher.systemPrompt(app.settings.agentNameOr(), app.settings.personalityInstruction())"))
        // AI 라우터가 원격 경로/기기 경로보다 먼저 들어간다 (키워드 확률 규칙보다 AI 판단 우선)
        val routerAt = engine.indexOf("IntentRouter.needsAiRouting(goal)")
        val routeRemoteAt = engine.indexOf("val route = if (attachments.isEmpty() && !imageModeOn && !videoModeOn && !learningModeOn) app.sync.routeRemote(goal)")
        assertTrue(routerAt in 1 until routeRemoteAt)
    }

    // ─────────── ⑥ Barge-in · 2-트랙 · 사고 과정 ───────────

    @Test
    fun bargeInGateAndStateTransition() {
        // 1.0.81 — 50~66dB · 주변소음+9dB / 1.0.90 — 에코 자가 끊김 방지: 4프레임 · 450ms 유예 · +10dB 또는 62dB
        assertEquals(4, BargeInGate.requiredFrames(hasProfile = false))
        assertEquals(4, BargeInGate.requiredFrames(hasProfile = true))
        assertEquals(300L, BargeInGate.START_GRACE_MS) // 1.0.112 — 끼어들기 유예 450→300ms
        assertEquals(50.0, BargeInGate.thresholdDb(null), 0.001)
        assertEquals(59.0, BargeInGate.thresholdDb(50.0), 0.001)
        assertEquals(66.0, BargeInGate.thresholdDb(80.0), 0.001)
        // 소리가 작으면(TTS 잔향) 절대 끊지 않는다
        assertFalse(BargeInGate.shouldInterrupt(10, 40.0, 50.0, hasProfile = false, speakerSimilarity = null))
        // 프레임이 부족하면 끊지 않는다
        assertFalse(BargeInGate.shouldInterrupt(1, 60.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertFalse(BargeInGate.shouldInterrupt(3, 60.0, 50.0, hasProfile = false, speakerSimilarity = null))
        assertTrue(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = false, speakerSimilarity = null))
        // 1.0.90 — 450ms 에코 안정화 유예 · 75dB 즉시 끊기
        assertFalse(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = false, speakerSimilarity = null, elapsedMs = 299L))
        assertTrue(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = false, speakerSimilarity = null, elapsedMs = 300L))
        assertTrue(BargeInGate.shouldInterrupt(1, 76.0, 50.0, hasProfile = false, speakerSimilarity = null))
        // 프로필이 있으면 화자 유사도까지 통과해야 한다
        assertFalse(BargeInGate.shouldInterrupt(5, 60.0, 50.0, hasProfile = true, speakerSimilarity = 0.1f))
        assertFalse(BargeInGate.shouldInterrupt(5, 60.0, 50.0, hasProfile = true, speakerSimilarity = null))
        assertTrue(BargeInGate.shouldInterrupt(4, 60.0, 50.0, hasProfile = true, speakerSimilarity = 0.6f))

        // SPEAKING 중 사용자 발화 → 즉시 LISTENING (말 중간 끊기)
        val speakingState = CaptionState(phase = CaptionPhase.SPEAKING, userText = "오늘 날씨 어때", noxText = "오늘은 맑아요")
        val cut = ContinuousVoiceFlow.onBargeIn(speakingState)
        assertEquals(CaptionPhase.LISTENING, cut.phase)
        assertEquals(null, cut.mood)

        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("val monitor = BargeInMonitor(this, app.voiceProfile)"))
        assertTrue(svc.contains("bargeInterrupted = true"))
        assertTrue(svc.contains("ContinuousVoiceFlow.onBargeIn(FloatingVoiceUi.state)"))
        assertTrue(svc.contains("delay(BARGE_IN_RELEASE_DELAY_MS)"))
        val main = mainSrc("ui/MainActivity.kt")
        assertTrue(main.contains("private fun startBargeInMonitor()"))
        assertTrue(main.contains("BargeInMonitor(this, app.voiceProfile)"))
        assertTrue(main.contains("stopBargeInMonitor()"))
    }

    @Test
    fun twoTrackVoiceSplitsTalkingAiAndWorkerAi() {
        assertTrue(VoiceTracks.needsBackgroundWorker("유튜브에서 고양이 영상 찾아줘"))
        assertTrue(VoiceTracks.needsBackgroundWorker("리액트로 게임 만들어줘"))
        assertTrue(VoiceTracks.needsBackgroundWorker("휴대폰 잠금해제 해줘"))
        assertFalse(VoiceTracks.needsBackgroundWorker("고마워"))
        assertFalse(VoiceTracks.needsBackgroundWorker("그만"))

        val q = VoiceTaskResultQueue()
        assertEquals(0, q.size())
        q.enqueue("유튜브 검색", "고양이 영상 3개를 찾았어요.")
        assertEquals(1, q.size())
        val r = q.poll()!!
        assertEquals("유튜브 검색", r.command)
        assertTrue(VoiceTracks.completionNotice(r).startsWith(VoiceTracks.COMPLETION_PREFIX))
        assertTrue(VoiceTracks.completionNotice(r).contains("고양이 영상"))
        assertEquals(null, q.poll())
        q.enqueue("a", "결과"); q.enqueue("b", "결과2")
        q.clear(); assertEquals(0, q.size())
        assertTrue(VoiceTracks.WORKER_ACK.contains("뒤에서 처리해 둘게"))

        val svc = mainSrc("voice/AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("private fun startBackgroundWorker(app: NexusApp, command: String)"))
        assertTrue(svc.contains("private suspend fun quickVoiceTrackReply(app: NexusApp, command: String): AgentReply"))
        assertTrue(svc.contains("VoiceTracks.needsBackgroundWorker(command)"))
        assertTrue(svc.contains("VoiceTracks.completionNotice(completedTask)"))
        assertTrue(svc.contains("val completedTask = taskResults.poll()"))
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("suspend fun quickVoiceChat(command: String, onDelta: ((String) -> Unit)? = null): String"))
        assertTrue(engine.contains("!app.voiceWorkerTrack"))
        assertTrue(mainSrc("NexusApp.kt").contains("var voiceWorkerTrack: Boolean = false"))
    }

    @Test
    fun claudeStyleThinkingLogIsRecordedAndShown() {
        assertEquals("", AgentState().thinkingLog)
        assertEquals("", ChatItem(Role.NEXUS, "안녕").thinkingLog)
        val engine = mainSrc("agent/AgentEngine.kt")
        assertTrue(engine.contains("private fun think(line: String)"))
        assertTrue(engine.contains("thinkingLog = next.takeLast(THINKING_LOG_MAX_CHARS)"))
        assertTrue(engine.contains("withThinking(ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, display, model = model, sources = sources, streamed = streamed, thinkingFailed = status != \"done\", writingBox = writingBox)))"))
        assertTrue(engine.contains("IntentRouter.thoughtFor(route, goal)"))
        assertTrue(mainSrc("data/HistoryStore.kt").contains("thinkingLog"))
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("private fun ChatThinkingCard("))
        assertTrue(home.contains("ChatThinkingCard(item.thinkingLog"))
        assertTrue(home.contains("생각 과정"))
        assertFalse(home.contains("요청 정리 · 완료 (\${state.steps.size}단계)"))
        assertTrue(home.contains("state.thinkingLog.isNotBlank()"))
    }

    // ─────────── ⑦ TTS 속도 · 재타이핑 방지 ───────────

    @Test
    fun fastTtsWithCooldownAndNoRetyping() {
        assertTrue(VoiceTuning.FIRST_CHUNK_TIMEOUT_MS <= 800L)
        assertEquals(800L, VoiceTuning.FIRST_CHUNK_TIMEOUT_MS)
        assertEquals(2, VoiceTuning.CLOUD_FAIL_LIMIT)
        assertEquals(180_000L, VoiceTuning.CLOUD_COOLDOWN_MS)
        var st = VoiceTuning.CloudCooldown.State()
        st = VoiceTuning.CloudCooldown.onFailure(st, 1000L)
        assertFalse(VoiceTuning.CloudCooldown.isCoolingDown(st, 1000L))
        st = VoiceTuning.CloudCooldown.onFailure(st, 2000L)
        assertTrue(VoiceTuning.CloudCooldown.isCoolingDown(st, 2001L))
        assertFalse(VoiceTuning.CloudCooldown.isCoolingDown(st, 2000L + VoiceTuning.CLOUD_COOLDOWN_MS))
        val ok = VoiceTuning.CloudCooldown.onSuccess()
        assertFalse(VoiceTuning.CloudCooldown.isCoolingDown(ok, 2001L))
        val speaker = mainSrc("voice/Speaker.kt")
        assertTrue(speaker.contains("val cloudBlocked = isCloudCoolingDown()"))
        assertTrue(speaker.contains("recordCloudFailure()"))
        assertTrue(speaker.contains("fun isCloudCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean"))
        assertTrue(speaker.contains("if (isCloudCoolingDown()) return null"))

        // 재타이핑 제거: 스트리밍으로 보인 답변은 즉시 완성 고정
        assertTrue(ReplyTyping.instant(alreadyStreamed = true, voiceOn = true, speechEnded = false))
        assertTrue(ReplyTyping.instant(alreadyStreamed = true, voiceOn = false, speechEnded = false))
        assertFalse(ReplyTyping.instant(alreadyStreamed = false, voiceOn = false, speechEnded = false))
        assertEquals(100, ReplyTyping.initialChars(true, 100, true, true, true, false, 30))
        assertEquals(0, ReplyTyping.initialChars(true, 100, false, false, false, false, 0))
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("var typedChars by remember(item.id)"))
        assertTrue(home.contains("val alreadyTyped = alreadyShown || typingKey in finishedTyping"))
        // 발화가 방금 끝났으면 2.5초를 기다리지 않는다
        assertTrue(mainSrc("voice/AlwaysOnVoiceService.kt").contains("System.currentTimeMillis() - endedAt < 1_500L"))
    }

    // ─────────── ⑧ 스킬 216개 (신규 106개) · 버전 ───────────

    @Test
    fun skillsExpandedTo216WithRealHandlers() {
        val v = SkillRegistry.validate()
        assertTrue("검증 문제: ${v.problems}", v.ok)
        assertEquals(216, SkillRegistry.all.size)
        assertEquals(16, SkillCategory.entries.size)
        assertEquals((1..216).toList(), SkillRegistry.all.map { it.no }.sorted())
        assertEquals(SkillRegistry.all.size, SkillRegistry.all.map { it.id }.distinct().size)
        assertEquals(SkillRegistry.all.size, SkillRegistry.all.map { it.name }.distinct().size)
        val expected = mapOf(
            SkillCategory.CALC to 18, SkillCategory.STUDY to 18, SkillCategory.DOCS to 15,
            SkillCategory.DATA to 15, SkillCategory.MODULE to 22, SkillCategory.DEVICE to 18,
        )
        expected.forEach { (c, n) -> assertEquals("${c.label} 개수", n, SkillRegistry.byCategory(c).size) }
        SkillRegistry.all.drop(110).forEach { s ->
            assertTrue("#${s.no} 지침", s.instruction.length >= 10)
            assertTrue("#${s.no} 루브릭", s.rubric.isNotEmpty())
            assertTrue("#${s.no} 도구", s.tools.isNotEmpty())
            assertTrue("#${s.no} 예시", s.example.isNotBlank())
            assertTrue("#${s.no} 키워드", s.keywords.isNotEmpty())
            assertTrue("#${s.no} 결정적 핸들러", s.id in SkillRuntime.DIRECT_SKILLS)
            assertTrue("#${s.no} 직접 실행", SkillRuntime.runDirect(s.id, s.example)?.isNotBlank() == true)
        }
        assertTrue(SkillRuntime.selfTest().isEmpty())
        assertTrue(SkillRuntime.DIRECT_SKILLS.size >= 150)
        val block = SkillRegistry.promptBlock()
        SkillRegistry.all.forEach { assertTrue("프롬프트 누락: ${it.name}", block.contains(it.name)) }

        // 대표 실행 결과 (껍데기가 아니라 실제 계산·파서·코드/명령)
        assertTrue(SkillRuntime.runDirect("quadratic_solver", "1 2 -3")!!.contains("서로 다른 두 실근"))
        assertTrue(SkillRuntime.runDirect("derivative_calculator", "3x^2+2x-5")!!.contains("6x + 2"))
        assertTrue(SkillRuntime.runDirect("integral_calculator", "3x^2+2x")!!.contains("+ C"))
        assertTrue(SkillRuntime.runDirect("base_converter", "255")!!.contains("11111111"))
        assertTrue(SkillRuntime.runDirect("base_converter", "255")!!.contains("FF"))
        assertTrue(SkillRuntime.runDirect("number_factors", "84 60")!!.contains("12"))
        assertTrue(SkillRuntime.runDirect("physics_kinematics", "0 10 5 0")!!.contains("125"))
        assertTrue(SkillRuntime.runDirect("ohm_law_calc", "9 3")!!.contains("3 A"))
        assertTrue(SkillRuntime.runDirect("statistics_summary", "70 80 85 90 95")!!.contains("평균"))
        assertTrue(SkillRuntime.runDirect("flashcard_csv", "DNA:유전 물질;RNA:단백질 합성")!!.contains("term,definition"))
        assertTrue(SkillRuntime.runDirect("csv_to_markdown_table", "이름,점수\n철수,90")!!.contains("| 이름 | 점수 |"))
        assertTrue(SkillRuntime.runDirect("quiz_mc_builder", "세포핵:유전정보 저장;미토콘드리아:ATP 생성")!!.contains("정답"))
        assertTrue(SkillRuntime.runDirect("ieee_formatter", "Hinton G. Deep Learning. Nature 2015")!!.contains("[1]"))
        assertTrue(SkillRuntime.runDirect("doi_link_normalizer", "10.1038/nature14539")!!.contains("https://doi.org/"))
        assertTrue(SkillRuntime.runDirect("csv_to_chart_block", "1월,120\n2월,150")!!.contains("{chart"))
        assertTrue(SkillRuntime.runDirect("three_orbit_gallery", "스마트워치")!!.contains("<canvas"))
        assertTrue(SkillRuntime.runDirect("three_orbit_gallery", "스마트워치")!!.contains("requestAnimationFrame"))
        assertTrue(SkillRuntime.runDirect("three_sky_shader", "노을")!!.contains("gl_FragColor"))
        assertTrue(SkillRuntime.runDirect("pathfinding_astar", "A*")!!.contains("closed.add"))
        assertTrue(SkillRuntime.runDirect("game_tetris_mini", "테트리스")!!.contains("ArrowLeft"))
        assertTrue(SkillRuntime.runDirect("game_pong_mini", "퐁")!!.contains("requestAnimationFrame"))
        assertTrue(SkillRuntime.runDirect("audio_step_sequencer", "808")!!.contains("AudioContext"))
        assertTrue(SkillRuntime.runDirect("webui_glassmorphism", "카드")!!.contains("backdrop-filter"))
        assertTrue(SkillRuntime.runDirect("device_lock_tag", "화면 잠가")!!.contains("({({({lock})})})"))
        assertTrue(SkillRuntime.runDirect("screenshot_tag", "스크린샷")!!.contains("({({({screenshot})})})"))
        assertTrue(SkillRuntime.runDirect("alarm_tag", "7 30")!!.contains("({({({alarm 7 30})})})"))
        assertTrue(SkillRuntime.runDirect("volume_tag", "40")!!.contains("({({({volume 40})})})"))
        assertTrue(SkillRuntime.runDirect("focus_timer_50_10", "집중")!!.contains("50:00"))
        assertTrue(SkillRuntime.runDirect("bmi_bmr_calc", "170 65 17 남")!!.contains("BMI"))
        assertTrue(SkillRuntime.runDirect("case_converter", "hello world game")!!.contains("snake_case: hello_world_game"))
        assertTrue(SkillRuntime.runDirect("palindrome_check", "level")!!.contains("예"))
        assertTrue(SkillRuntime.runDirect("hangul_jamo", "가나다")!!.contains("ㄱ"))
    }

    @Test
    fun version80AndReadme() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=124"))
        assertTrue(props.contains("versionName=1.0.124"))
        assertEquals(124, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.80"))
        assertTrue(readme.indexOf("## NOX 1.0.80") < readme.indexOf("## NOX 1.0.79"))
        assertTrue(readme.contains("Version180Test.kt"))
        assertTrue(readme.contains("({({({"))
    }
}
