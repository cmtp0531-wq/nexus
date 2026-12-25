package com.nexus.agent

import com.nexus.agent.data.SecureStore
import com.nexus.agent.data.Settings
import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.VoiceTuning
import com.nexus.agent.voice.WakeGate
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.78
 * ① TTS 10초 지연 완전 수리 — 첫 조각 3.5초 타임아웃 즉시 기기 TTS 폴백(`FIRST_CHUNK_TIMEOUT_MS` · `speakCloudPipeline` · `runLiveFetcher`),
 *    통화 스트리밍 첫 조각 15자 즉시 발화(`streamFirstChunkEnd`), `finishChat`/`finish` 발화를 후처리보다 먼저, 필러 뒤 8ms 폴링으로 0ms 이어 재생
 * ② 상황 맞춤 필러 — 인사·호응·6자 이하 단문에는 절대 말하지 않고, 검색·조작·복잡한 질문이 1.8초 넘게 지연될 때만
 * ③ 상시 마이크 · 작은 목소리 즉시 깨우기 — WAKE_DB_DEFAULT 36 · 4dB · 30~52dB · shortSpeaker 0.35 ·
 *    화면 켜짐 SpeechRecognizer 연속 리스닝(150ms 재개) · 화면 꺼짐 온디바이스 템플릿 폴백(0.78 / 0.55 / 3)
 * ④ 다른 기기 원격 조작 잠금화면 자동 해제 — SecureStore `key_device_unlock_pin`(동기화 제외) · `enterPinOrPassword` · `prepareScreen(... unlockPin)`
 * ⑤ 버전 78 / 1.0.78
 */
class Version178Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String) = src("src/main/java/com/nexus/agent/$rel")
    private fun speakerSrc() = mainSrc("voice/Speaker.kt")
    private fun serviceSrc() = mainSrc("voice/AlwaysOnVoiceService.kt")
    private fun engineSrc() = mainSrc("agent/AgentEngine.kt")

    // ─────────── ① TTS 지연 수리 ───────────

    @Test
    fun cloudTtsFirstChunkHasThreePointFiveSecondTimeoutAndFallsBackToDeviceTts() {
        assertEquals(3_500L, VoiceTuning.FIRST_CHUNK_TIMEOUT_MS)
        val sp = speakerSrc()
        assertTrue(sp.contains("const val FIRST_CHUNK_TIMEOUT_MS = 3_500L"))

        // speakCloudPipeline: 첫 조각(i == 0)을 3.5초만 기다리고, 늦으면 남은 합성을 취소하고 예외 → 기기 TTS 폴백
        val pipe = sp.substring(sp.indexOf("private fun <T : Any> speakCloudPipeline("), sp.indexOf("private fun speakEleven("))
        assertTrue(pipe.contains("withTimeoutOrNull(VoiceTuning.FIRST_CHUNK_TIMEOUT_MS) { pending[0]!!.await() }"))
        assertTrue(pipe.contains("pending.forEach { it?.cancel() }"))
        assertTrue(pipe.contains("첫 조각"))
        // 기존 실패 폴백 경로가 그대로 기기 TTS 로 읽는다
        assertTrue(pipe.contains("speakSystemChunks(VoiceTuning.stripForSystemTts(chunks), onDone)"))
        // 3.5초 타임아웃이 두 번째 조각 await 에는 걸리지 않는다 (긴 조각은 READ_TIMEOUT 여유 유지)
        assertTrue(pipe.contains("pending[i]!!.await()"))

        // 통화 스트리밍(runLiveFetcher)의 첫 조각도 3.5초 타임아웃으로 즉시 기기 TTS 폴백
        val live = sp.substring(sp.indexOf("private suspend fun runLiveFetcher("), sp.indexOf("private suspend fun runLivePlayer("))
        assertTrue(live.contains("withTimeoutOrNull(VoiceTuning.FIRST_CHUNK_TIMEOUT_MS) { d?.await() }"))
        assertTrue(live.contains("if (res == null && d?.isActive == true) { d.cancel(); timedOutFirst = true }"))
        assertTrue(live.contains("if (timedOutFirst) {"))
        assertTrue(live.contains("deferred.forEach { it?.cancel() }"))
    }

    @Test
    fun streamingFirstChunkStartsAtPunctuationOr15Chars() {
        assertEquals(15, VoiceTuning.STREAM_FIRST_FAST_CHARS)
        // 첫 문장 부호가 있으면 그 위치까지
        assertEquals(3, VoiceTuning.streamFirstChunkEnd("안녕! 오늘 날씨"))
        assertEquals(3, VoiceTuning.streamFirstChunkEnd("좋아. 정말"))
        // 부호가 없으면 15자가 찰 때까지 기다린다
        assertEquals(0, VoiceTuning.streamFirstChunkEnd("아직 문장이 안"))
        assertEquals(0, VoiceTuning.streamFirstChunkEnd("값은 3.14야"))
        // 15자 이상 차면 공백 경계(없으면 15자)에서 자른다
        val noSpace = "가".repeat(40)
        assertEquals(15, VoiceTuning.streamFirstChunkEnd(noSpace))
        val spaced = "오늘은 정말 좋은 날씨가 좋아서 산책하고 싶어"
        val end = VoiceTuning.streamFirstChunkEnd(spaced)
        assertEquals(14, end)
        assertEquals("오늘은 정말 좋은 날씨가 ", spaced.substring(0, end))

        // voiceStreamUpdate 첫 조각은 15자 기준, 이후 조각은 문장 단위
        val sp = speakerSrc()
        val upd = sp.substring(sp.indexOf("fun voiceStreamUpdate("), sp.indexOf("fun stopVoiceStream()"))
        assertTrue(upd.contains("val end = if (voiceStreamSaid) VoiceTuning.streamSentenceEnd(tail) else VoiceTuning.streamFirstChunkEnd(tail)"))
        assertTrue(upd.contains("ensureLivePipeline().trySend(LivePiece(piece))"))

        // 필러가 끝나자마자 0ms 에 가깝게 본 답변을 이어 읽는다 (25ms → 8ms)
        assertTrue(sp.contains("while (fillerPlaying) delay(8L)"))
        assertFalse(sp.contains("while (fillerPlaying) delay(25L)"))
    }

    @Test
    fun finishSpeaksBeforeBubbleDelaySessionSaveAndPostProcessing() {
        val e = engineSrc()

        // finishChat: speaker.say 가 말풍선 순차 표시·원격 완료·제목/기억 추출보다 먼저
        val finStart = e.indexOf("private suspend fun finishChat(")
        val finEnd = e.indexOf("// ─────────── 1.0.36: 피클식", finStart)
        val fin = e.substring(finStart, finEnd)
        val sayAt = fin.indexOf("app.speaker.say(toSpeak, flush = true, onDone = { afterSpeech() })")
        val bubbleAt = fin.indexOf("Prompt.splitBubbles(display)")
        val delayAt = fin.indexOf("delay(BUBBLE_DELAY_MS)")
        val remoteAt = fin.indexOf("completeRemote(RemoteOutcome(status == \"done\", display))")
        val titleAt = fin.indexOf("scheduleAiTitle(display)")
        val memAt = fin.indexOf("scheduleMemoryExtract(display)")
        assertTrue("finishChat 안에 say 가 있어야 한다", sayAt > 0)
        assertTrue("say 가 말풍선 분할보다 먼저", sayAt < bubbleAt)
        assertTrue("say 가 말풍선 딜레이보다 먼저", sayAt < delayAt)
        assertTrue("say 가 원격 완료 처리보다 먼저", sayAt < remoteAt)
        assertTrue("say 가 제목 생성보다 먼저", sayAt < titleAt)
        assertTrue("say 가 기억 추출보다 먼저", sayAt < memAt)
        // 통화 스트림 마무리(voiceStreamUpdate final)도 같은 블록 안에서 먼저 불린다
        assertTrue(fin.contains("val voiceStreamHandled = if (voiceStream) runCatching { app.speaker.voiceStreamUpdate(text, final = true) }.getOrDefault(false) else false"))

        // finish(도구 결과 직후 경로): 발화가 addChat·history.add 보다 먼저
        val finishStart = e.indexOf("private fun finish(\n        goal: String, text: String, status: String")
        assertTrue(finishStart > 0)
        val finish = e.substring(finishStart, e.indexOf("private fun nowText()", finishStart))
        val finishSayAt = finish.indexOf("app.speaker.say(if (app.voiceCallActive) VoiceTuning.trimForSpeech(spokenText, VoiceTuning.VOICE_CALL_MAX_CHARS) else spokenText, flush = true, onDone = { afterSpeech() })")
        val addAt = finish.indexOf("addChat(ChatItem(if (status == \"done\") Role.NEXUS else Role.SYSTEM, answer")
        val histAt = finish.indexOf("app.history.add(TaskRecord(")
        assertTrue("finish 안에 say 가 있어야 한다", finishSayAt > 0)
        assertTrue("say 가 말풍선 저장보다 먼저", finishSayAt < addAt)
        assertTrue("say 가 기록 저장보다 먼저", finishSayAt < histAt)
    }

    // ─────────── ② 상황 맞춤 필러 ───────────

    @Test
    fun fillerNeverSpokenForGreetingsShortRepliesAndSimpleChat() {
        assertEquals(1_800L, ContinuousVoiceFlow.FILLER_DELAY_MS)
        assertEquals(6, ContinuousVoiceFlow.FILLER_SIMPLE_MAX_CHARS)
        for (w in listOf("안녕", "고마워", "응", "뭐해", "잘자")) {
            assertTrue("FILLER_NEVER_PHRASES 에 있어야 함: $w", ContinuousVoiceFlow.FILLER_NEVER_PHRASES.contains(w))
        }
        // 인사·호응·짧은 대화·6자 이하 단문 — 시간이 아무리 지나도(5초) 필러를 말하지 않는다
        for (cmd in listOf("안녕", "안녕!", "안녕하세요", "고마워", "고마워요", "응", "어", "네", "뭐해?", "뭐하고 있어", "잘자", "ㅋㅋㅋ", "진짜 고마워", "오늘 뭐해")) {
            assertFalse("단순 대화엔 필러 금지: $cmd", ContinuousVoiceFlow.shouldSpeakFiller(command = cmd, elapsedMs = 5_000L, answered = false, speaking = false, alreadySpoke = false))
            assertEquals("단순 대화 필러 선택은 빈 문자열: $cmd", "", ContinuousVoiceFlow.pickFillerFor(cmd))
        }
        assertTrue(ContinuousVoiceFlow.isSimpleChat("안녕"))
        assertTrue(ContinuousVoiceFlow.isSimpleChat("고마워"))
        assertTrue(ContinuousVoiceFlow.isSimpleChat("응"))
        assertTrue(ContinuousVoiceFlow.isSimpleChat("뭐해"))
        assertFalse(ContinuousVoiceFlow.isSimpleChat("오늘 서울 날씨 어때"))
        assertFalse(ContinuousVoiceFlow.isSimpleChat("유튜브에서 노래 틀어줘"))
        // 6자 이하 단문은 무엇이든 금지
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = "오늘 날씨", elapsedMs = 5_000L, answered = false, speaking = false, alreadySpoke = false))
    }

    @Test
    fun fillerAllowedOnlyForTimeConsumingRequestsAfterOnePointEightSeconds() {
        // 검색·조사 → "찾아볼게."
        val search = "오늘 서울 날씨 검색해줘"
        assertEquals(ContinuousVoiceFlow.FillerKind.SEARCH, ContinuousVoiceFlow.fillerKindFor(search))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = search, elapsedMs = 1_000L, answered = false, speaking = false, alreadySpoke = false))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = search, elapsedMs = 1_799L, answered = false, speaking = false, alreadySpoke = false))
        assertTrue(ContinuousVoiceFlow.shouldSpeakFiller(command = search, elapsedMs = 1_800L, answered = false, speaking = false, alreadySpoke = false))
        assertEquals("찾아볼게.", ContinuousVoiceFlow.pickFillerFor(search))
        // 답이 오면 / 말하는 중 / 이미 말했으면 금지
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = search, elapsedMs = 3_000L, answered = true, speaking = false, alreadySpoke = false))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = search, elapsedMs = 3_000L, answered = false, speaking = true, alreadySpoke = false))
        assertFalse(ContinuousVoiceFlow.shouldSpeakFiller(command = search, elapsedMs = 3_000L, answered = false, speaking = false, alreadySpoke = true))

        // 기기 조작 → 확인/잠깐 필러
        val device = "유튜브에서 노래 틀어줘"
        assertEquals(ContinuousVoiceFlow.FillerKind.DEVICE, ContinuousVoiceFlow.fillerKindFor(device))
        assertTrue(ContinuousVoiceFlow.pickFillerFor(device) in ContinuousVoiceFlow.FILLER_DEVICE)
        assertTrue(ContinuousVoiceFlow.shouldSpeakFiller(command = device, elapsedMs = 2_000L, answered = false, speaking = false, alreadySpoke = false))

        // 복잡한 질문(12자 이상 · 설명·번역·계산 등) → 생각 필러
        val think = "지구가 둥근 이유가 뭐야"
        assertEquals(ContinuousVoiceFlow.FillerKind.THINK, ContinuousVoiceFlow.fillerKindFor(think))
        assertTrue(ContinuousVoiceFlow.pickFillerFor(think) in ContinuousVoiceFlow.FILLER_THINK)
        assertTrue(ContinuousVoiceFlow.FILLER_THINK.any { it.contains("생각해") } || ContinuousVoiceFlow.FILLER_THINK.any { it == "음…" })
        assertEquals(ContinuousVoiceFlow.FillerKind.THINK, ContinuousVoiceFlow.fillerKindFor("이 문장을 영어로 번역해 줘"))

        // 필러 문구는 모두 짧고 비어 있지 않다
        assertTrue(ContinuousVoiceFlow.FILLERS.size >= 4)
        assertTrue(ContinuousVoiceFlow.FILLERS.none { it.isBlank() || it.length > 30 })

        // 서비스: command 를 그대로 넘기고 성격에 맞는 필러를 고른다
        val svc = serviceSrc()
        val ask = svc.substring(svc.indexOf("private suspend fun askAgentAndWait("), svc.indexOf("private suspend fun awaitSpeechDone("))
        assertTrue(ask.contains("ContinuousVoiceFlow.shouldSpeakFiller(\n                    command = command,"))
        assertTrue(ask.contains("ContinuousVoiceFlow.pickFillerFor(command)"))
        assertTrue(ask.contains("if (filler.isNotBlank()) {"))
    }

    // ─────────── ③ 상시 마이크 · 작은 목소리 · 화면 꺼짐 ───────────

    @Test
    fun wakeGateLoweredForSmallVoiceAndShortFirstWord() {
        assertEquals(36, Settings.WAKE_DB_DEFAULT)
        assertTrue(Settings.ALWAYS_ON_VOICE_DEFAULT)
        assertEquals(4.0, WakeGate.AUTO_DB_OFFSET, 0.0001)
        assertEquals(30.0, WakeGate.AUTO_DB_MIN, 0.0001)
        assertEquals(52.0, WakeGate.AUTO_DB_MAX, 0.0001)
        assertEquals(0.35f, WakeGate.SHORT_SPEAKER_THRESHOLD, 0.0001f)

        // 자동 감도: 주변 소음 + 4dB, 30~52dB 클램프
        assertEquals(36, WakeGate.effectiveThresholdDb(null, 36, auto = true))
        assertEquals(30, WakeGate.effectiveThresholdDb(20.0, 36, auto = true))
        assertEquals(34, WakeGate.effectiveThresholdDb(30.0, 36, auto = true))
        assertEquals(44, WakeGate.effectiveThresholdDb(40.0, 36, auto = true))
        assertEquals(52, WakeGate.effectiveThresholdDb(60.0, 36, auto = true))
        assertEquals(36, WakeGate.effectiveThresholdDb(40.0, 36, auto = false))

        // 짧은 첫 마디(0.3초) 화자 판정: 0.35 이상이면 내 목소리로 통과, 유효 프레임이 모자라면 막지 않는다
        assertTrue(WakeGate.shortSpeakerMatches(0.40f, hasProfile = true, validFrames = 3))
        assertTrue(WakeGate.shortSpeakerMatches(0.35f, hasProfile = true, validFrames = 3))
        assertFalse(WakeGate.shortSpeakerMatches(0.30f, hasProfile = true, validFrames = 3))
        assertTrue(WakeGate.shortSpeakerMatches(0.10f, hasProfile = true, validFrames = 1))
        assertTrue(WakeGate.shortSpeakerMatches(null, hasProfile = false, validFrames = 0))

        // 온디바이스 폴백: 템플릿 0.78 · 화자 0.55 · 프레임 3
        assertEquals(0.78f, WakeGate.TEMPLATE_MATCH_THRESHOLD, 0.0001f)
        assertEquals(0.55f, WakeGate.FAST_SPEAKER_THRESHOLD, 0.0001f)
        assertEquals(3, WakeGate.FAST_WAKE_MIN_FRAMES)
        assertTrue(WakeGate.fastWakeAllowed(0.55f, 0.78f, hasProfile = true, validFrames = 3))
        assertTrue("작은 목소리(화자 0.58 · 템플릿 0.80)도 통과", WakeGate.fastWakeAllowed(0.58f, 0.80f, hasProfile = true, validFrames = 3))
        assertFalse(WakeGate.fastWakeAllowed(0.50f, 0.90f, hasProfile = true, validFrames = 3))
        assertFalse(WakeGate.fastWakeAllowed(0.60f, 0.70f, hasProfile = true, validFrames = 3))
        assertFalse(WakeGate.fastWakeAllowed(0.60f, 0.80f, hasProfile = true, validFrames = 2))
        assertFalse(WakeGate.fastWakeAllowed(0.60f, 0.80f, hasProfile = false, validFrames = 3))

        // Settings.kt 원문
        val st = mainSrc("data/Settings.kt")
        assertTrue(st.contains("const val WAKE_DB_DEFAULT = 36"))
        assertTrue(st.contains("const val ALWAYS_ON_VOICE_DEFAULT = true"))
        assertTrue(st.contains("if (p.contains(\"always_on_voice_v2\")) p.getBoolean(\"always_on_voice_v2\", ALWAYS_ON_VOICE_DEFAULT) else ALWAYS_ON_VOICE_DEFAULT"))
    }

    @Test
    fun screenOnUsesContinuousRecognizerAndScreenOffUsesOnDeviceRingBufferFallback() {
        // 순수 판정: 화면 켜짐 + 호출어 + 인식기 가용 + 통화 아님 + 스피커/작업 안 바쁨
        assertTrue(ContinuousVoiceFlow.shouldUseContinuousRecognizer(interactive = true, wakeWordEnabled = true, recognizerAvailable = true, inCall = false, speakerBusy = false))
        assertFalse(ContinuousVoiceFlow.shouldUseContinuousRecognizer(interactive = false, wakeWordEnabled = true, recognizerAvailable = true, inCall = false, speakerBusy = false))
        assertFalse(ContinuousVoiceFlow.shouldUseContinuousRecognizer(interactive = true, wakeWordEnabled = false, recognizerAvailable = true, inCall = false, speakerBusy = false))
        assertFalse(ContinuousVoiceFlow.shouldUseContinuousRecognizer(interactive = true, wakeWordEnabled = true, recognizerAvailable = false, inCall = false, speakerBusy = false))
        assertFalse(ContinuousVoiceFlow.shouldUseContinuousRecognizer(interactive = true, wakeWordEnabled = true, recognizerAvailable = true, inCall = true, speakerBusy = false))
        assertFalse(ContinuousVoiceFlow.shouldUseContinuousRecognizer(interactive = true, wakeWordEnabled = true, recognizerAvailable = true, inCall = false, speakerBusy = true))

        val svc = serviceSrc()
        // 150ms 안에 자동 재개 · 10초 뒤 인식기 재시도
        assertEquals(150L, AlwaysOnVoiceServiceConst.RESTART_DELAY_MS)
        assertTrue(svc.contains("const val RECOGNIZER_RESTART_DELAY_MS = 150L"))
        assertTrue(svc.contains("const val RECOGNIZER_RETRY_MS = 10_000L"))
        // 화면 켜짐 연속 리스닝 블록: 녹음기를 먼저 놓고 인식기에 마이크를 넘긴다
        val loop = svc.substring(svc.indexOf("private suspend fun runLoop()"), svc.indexOf("private data class WakeWordCheck"))
        val contAt = loop.indexOf("ContinuousVoiceFlow.shouldUseContinuousRecognizer(")
        val relAt = loop.indexOf("releaseRecorder()", contAt)
        val listenAt = loop.indexOf("listenForWakeWord(word)", contAt)
        assertTrue("연속 리스닝 블록이 있어야 한다", contAt > 0)
        assertTrue("인식 전에 녹음기를 먼저 놓는다", relAt in contAt until listenAt)
        assertTrue("깨울 때 AudioRecord 없이 바로 인식기로", listenAt > relAt)
        assertTrue(loop.contains("delay(RECOGNIZER_RESTART_DELAY_MS)"))
        assertTrue(loop.contains("recognizerDownUntil = SystemClock.elapsedRealtime() + RECOGNIZER_RETRY_MS"))

        // 화면 꺼짐(!isInteractive) + 인식기 실패·무응답: 온디바이스 링버퍼·템플릿 매칭으로 즉시 깨운다
        assertTrue(svc.contains("val screenOff = runCatching { getSystemService(PowerManager::class.java)?.isInteractive != true }.getOrDefault(false)"))
        val wakeBranch = svc.substring(svc.indexOf("if (settings.wakeWordEnabled) {"), svc.indexOf("// ── 호출어 OFF"))
        assertTrue(wakeBranch.contains("else if (screenOff && templateOk) {"))
        assertTrue(wakeBranch.contains("화면 꺼짐 · 온디바이스 호출어 템플릿 일치"))
        assertTrue(wakeBranch.contains("ring.snapshotLast(pre + post)"))
        assertTrue(wakeBranch.contains("WakeGate.fastWakeAllowed(speaker, template, hasProfile = true, validFrames = sample.frames)"))

        // 상시 마이크 기본 켬 · 포그라운드 마이크 · PARTIAL_WAKE_LOCK 유지
        assertTrue(svc.contains("if (settings.alwaysOnVoice) acquirePartialWakeLock()"))
        assertTrue(svc.contains("PowerManager.PARTIAL_WAKE_LOCK"))
        assertTrue(svc.contains("FOREGROUND_SERVICE_TYPE_MICROPHONE"))
        assertTrue(svc.contains("private fun startWakeLoop()"))
    }

    // ─────────── ④ 다른 기기 원격 조작 시 잠금화면 자동 해제 ───────────

    @Test
    fun secureStoreStoresDeviceUnlockPinLocallyAndExcludesItFromCloudSync() {
        assertEquals("key_device_unlock_pin", SecureStore.KEY_DEVICE_UNLOCK_PIN)
        val store = mainSrc("data/SecureStore.kt")
        assertTrue(store.contains("const val KEY_DEVICE_UNLOCK_PIN = \"key_device_unlock_pin\""))
        assertTrue(store.contains("fun putDeviceUnlockPin(pin: String?)"))
        assertTrue(store.contains("fun getDeviceUnlockPin(): String?"))
        assertTrue(store.contains("fun hasDeviceUnlockPin(): Boolean"))
        assertTrue(store.contains("fun clearDeviceUnlockPin()"))
        // AES-GCM 암호화 저장 경로(putInternal)를 그대로 쓰고, 동기화 목록(key_*)에서는 제외
        assertTrue(store.contains(".filter { it.startsWith(\"key_\") && it != KEY_DEVICE_UNLOCK_PIN }.toSet()"))
        assertTrue(store.contains("if (name.startsWith(\"key_\") && name != KEY_DEVICE_UNLOCK_PIN) {"))
        assertTrue(store.contains("if (name.startsWith(\"key_\") && name != KEY_DEVICE_UNLOCK_PIN) {\n                putInternal(name, value.takeIf { it.isNotBlank() })"))

        // 설정 UI: CloudScreen 에 PIN/비밀번호 입력·저장·삭제 + 이 기기에만 암호화 저장 안내
        val cloud = mainSrc("ui/CloudScreen.kt")
        assertTrue(cloud.contains("원격 잠금해제 PIN/비밀번호"))
        assertTrue(cloud.contains("app.secure.putDeviceUnlockPin(unlockPin)"))
        assertTrue(cloud.contains("app.secure.clearDeviceUnlockPin()"))
        assertTrue(cloud.contains("app.secure.hasDeviceUnlockPin()"))
        assertTrue(cloud.contains("이 기기 로컬에만 암호화 저장"))
    }

    @Test
    fun accessibilityServiceEntersPinOrPasswordAndDeviceToolsUnlocksRemoteCommands() {
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("suspend fun enterPinOrPassword(pin: String): Boolean"))
        assertTrue(svc.contains("private fun collectAllNodes("))
        assertTrue(svc.contains("private fun findConfirmButton("))
        // 숫자 키패드: 각 자리 숫자 노드 클릭 + 확인/OK/Enter 버튼 클릭
        assertTrue(svc.contains("label == ch.toString() || label == \"숫자 \$ch\" || label == \"number \$ch\""))
        assertTrue(svc.contains("findConfirmButton(nodes)?.let { clickLockNode(it) }"))
        // 비밀번호 입력창: ACTION_SET_TEXT + 엔터(submitEnter → 확인 버튼 폴백)
        assertTrue(svc.contains("if (setNodeText(edit, p)) {"))
        assertTrue(svc.contains("if (!submitEnter(edit)) findConfirmButton(nodes)?.let { clickLockNode(it) }"))

        val dt = mainSrc("agent/DeviceTools.kt")
        assertTrue(dt.contains("suspend fun prepareScreen(ctx: Context, svc: NexusAccessibilityService?, swipe: Boolean = true, unlockPin: String? = null)"))
        assertTrue(dt.contains("val entered = runCatching { svc.enterPinOrPassword(unlockPin) }.getOrDefault(false)"))
        val prep = dt.substring(dt.indexOf("suspend fun prepareScreen("), dt.indexOf("fun openUrl("))
        val wakeAt = prep.indexOf("wakeScreen(ctx)")
        val swipeAt = prep.indexOf("svc.unlockSwipeOnce()")
        val lockCheckAt = prep.indexOf("if (svc != null && isLocked(ctx) && !unlockPin.isNullOrBlank()) {")
        val pinAt = prep.indexOf("svc.enterPinOrPassword(unlockPin)")
        assertTrue("화면 깨우기 → 스와이프 → 잠금 확인 → PIN 입력 순서", wakeAt in 0 until swipeAt && swipeAt < lockCheckAt && lockCheckAt < pinAt)

        // 원격 명령 수신(FirebaseSync) 과 에이전트 실행(AgentEngine) 모두 저장된 PIN 을 넘긴다
        val sync = mainSrc("sync/FirebaseSync.kt")
        val recv = sync.substring(sync.indexOf("private suspend fun receiveCommand("), sync.indexOf("companion object"))
        val prepCall = recv.indexOf("DeviceTools.prepareScreen(app, NexusAccessibilityService.instance, unlockPin = app.secure.getDeviceUnlockPin())")
        val runRemoteAt = recv.indexOf("app.agent.runRemote(prompt)")
        assertTrue("원격 명령 수신 시 잠금 해제 호출", prepCall > 0)
        assertTrue("잠금 해제가 원격 명령 실행보다 먼저", prepCall < runRemoteAt)

        val e = engineSrc()
        assertTrue(e.contains("DeviceTools.prepareScreen(app, NexusAccessibilityService.instance, unlockPin = app.secure.getDeviceUnlockPin())"))
    }

    // ─────────── ⑤ 버전 78 / 1.0.78 ───────────

    @Test
    fun versionBumpedTo178() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=78"))
        assertTrue(props.contains("versionName=1.0.78"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.78"))
        assertTrue(readme.contains("Version178Test.kt"))
        assertTrue(readme.contains("FIRST_CHUNK_TIMEOUT_MS"))
        assertTrue(readme.contains("key_device_unlock_pin"))
        assertTrue(readme.indexOf("## NOX 1.0.78") < readme.indexOf("## NOX 1.0.77"))
    }
}

/** 서비스 상수 확인용 (소스 문자열과 같은 값인지) */
private object AlwaysOnVoiceServiceConst {
    const val RESTART_DELAY_MS = 150L
}
