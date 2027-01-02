package com.nexus.agent

import com.nexus.agent.ui.EmoRobotRenderer
import com.nexus.agent.ui.EmoFaceDriver
import com.nexus.agent.ui.Mood
import com.nexus.agent.ui.SpeakingMood
import com.nexus.agent.voice.AlwaysOnVoiceService
import com.nexus.agent.voice.CaptionPhase
import com.nexus.agent.voice.CaptionState
import com.nexus.agent.voice.ContinuousVoiceFlow
import com.nexus.agent.voice.ShortPhraseCache
import com.nexus.agent.voice.VoiceSpeakerGate
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.74 —
 * ① 마이크 즉시 켜기: "왜?" 로컬 파일 캐시(`ShortPhraseCache`) · 첫 1회만 API · 0ms 재생 · 끝나기 50ms 전 완료
 * ② 통화 중 SpeakerGate 이중 오픈 생략(`VoiceSpeakerGate.shouldGateBeforeListen`) · 상시 AudioRecord 즉시 양보(`yieldMicForListen`)
 *    · 고정 대기 35ms · 재청취 여유 40ms · SpeechInput 미리 생성(`prime`) · 첫 cancel() 생략
 * ③ EMO 웃는 표정 제거(차분한 기본 눈 매핑) · 집중/생각(`THINKING`·`FOCUSED`…) 찌푸림 렌더링
 * ④ 말할 때 문맥 표정(`SpeakingMood`): 태그 우선 + 태그 없는 응답 문맥 추론 · 플로팅 아이콘(`CaptionState.mood`)·앱 통화 화면 반영
 * ⑤ 버전 74 / 1.0.74
 */
class Version174Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private val voice = "src/main/java/com/nexus/agent/voice/"
    private val ui = "src/main/java/com/nexus/agent/ui/"

    // ─────────── ① "왜?" 짧은 고정 안내음 로컬 파일 캐시 ───────────

    @Test
    fun shortPhraseCacheKeysSeparateEngineAndVoice() {
        // 캐시 이름은 wake_why_{engine}_{voiceId} 형태로 엔진·목소리마다 달라야 한다
        val base = ShortPhraseCache.fileName(ShortPhraseCache.PREFIX_WAKE_WHY, "elevenlabs", "voiceA")
        assertEquals("wake_why_elevenlabs_voicea.mp3", base)
        val otherVoice = ShortPhraseCache.fileName(ShortPhraseCache.PREFIX_WAKE_WHY, "elevenlabs", "voiceB")
        val otherEngine = ShortPhraseCache.fileName(ShortPhraseCache.PREFIX_WAKE_WHY, "fish", "voiceA")
        val otherModel = ShortPhraseCache.fileName(ShortPhraseCache.PREFIX_WAKE_WHY, "elevenlabs", "voiceA", model = "eleven_v3")
        val otherEmotion = ShortPhraseCache.fileName(ShortPhraseCache.PREFIX_WAKE_WHY, "typecast", "voiceA", model = "ssfm-v30", emotion = "happy", tempo = 1.0)
        val otherTempo = ShortPhraseCache.fileName(ShortPhraseCache.PREFIX_WAKE_WHY, "typecast", "voiceA", model = "ssfm-v30", emotion = "happy", tempo = 1.2)
        assertTrue(base.startsWith("wake_why_elevenlabs_voicea"))
        assertFalse(base == otherVoice)
        assertFalse(base == otherEngine)
        assertFalse(base == otherModel)
        assertFalse(otherEmotion == otherTempo)
        assertEquals(5, setOf(base, otherVoice, otherEngine, otherModel, otherTempo).size)

        // 안내문 종류별 키
        assertEquals(ShortPhraseCache.PREFIX_WAKE_WHY, ShortPhraseCache.prefixFor(ContinuousVoiceFlow.WAKE_REPLY))
        assertEquals(ShortPhraseCache.PREFIX_WAKE_WHY, ShortPhraseCache.prefixFor("왜"))
        assertEquals(ShortPhraseCache.PREFIX_END_STOP, ShortPhraseCache.prefixFor(ContinuousVoiceFlow.END_REPLY_STOP))
        assertEquals(ShortPhraseCache.PREFIX_END_SILENT, ShortPhraseCache.prefixFor(ContinuousVoiceFlow.END_REPLY_SILENT))
        assertNull("일반 답변은 고정 안내음 캐시 대상이 아니다", ShortPhraseCache.prefixFor("오늘 날씨는 아주 맑고 바람도 시원해요."))

        // 캐시 히트 = 존재하고 비어 있지 않은 파일
        val dir = Files.createTempDirectory("nox174cache").toFile()
        try {
            val f = ShortPhraseCache.file(dir, ShortPhraseCache.PREFIX_WAKE_WHY, "fish", "voiceA", model = "s3")
            assertFalse(ShortPhraseCache.isHit(f))
            f.writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(ShortPhraseCache.isHit(f))
            assertFalse(ShortPhraseCache.isHit(File(dir, "tts_fish_123_0.mp3")))
        } finally {
            dir.deleteRecursively()
        }
        // 1.0.90 — 조기 리턴(TAIL_LEAD_MS) 제거: 실제 재생이 OnCompletionListener 에서 끝난 뒤 반환하고, 안전 타임아웃만 둔다
        assertEquals(6000L, ShortPhraseCache.PLAY_SAFETY_TIMEOUT_MS)
    }

    @Test
    fun speakerShortCachedPlaysWithoutNetworkOnHitAndCachesOnMiss() {
        val sp = src("${voice}Speaker.kt")
        assertTrue(sp.contains("object ShortPhraseCache"))
        assertTrue(sp.contains("fun sayShortCached(text: String, prefix: String = ShortPhraseCache.PREFIX_WAKE_WHY, onDone: (() -> Unit)? = null): Boolean"))
        assertTrue(sp.contains("private suspend fun playCachedShort(f: File, speed: Float)"))

        val fnStart = sp.indexOf("fun sayShortCached(")
        val fnEnd = sp.indexOf("private suspend fun playCachedShort(")
        assertTrue(fnStart > 0 && fnEnd > fnStart)
        val fn = sp.substring(fnStart, fnEnd)
        // 캐시 히트 분기에서는 네트워크(fetch*)를 전혀 부르지 않고 저장된 파일을 바로 재생한다
        val hitIdx = fn.indexOf("if (ShortPhraseCache.isHit(file)) {")
        val elseIdx = fn.indexOf("} else {", hitIdx)
        assertTrue(hitIdx > 0 && elseIdx > hitIdx)
        val hitBranch = fn.substring(hitIdx, elseIdx)
        assertTrue(hitBranch.contains("playCachedShort(file, speed)"))
        listOf("fetchEleven", "fetchFish", "fetchTypecast", "app.http", "ttsHttp", "fishHttp").forEach {
            assertFalse("캐시 히트 분기에 네트워크 호출($it)이 있으면 안 된다", hitBranch.contains(it))
        }
        // 캐시 미스일 때만 엔진별로 한 번 받아 캐시 파일(.tmp → rename)로 저장한다
        val missBranch = fn.substring(elseIdx, fn.indexOf("withContext(Dispatchers.Main)", elseIdx))
        assertTrue(missBranch.contains("fetchEleven") && missBranch.contains("fetchFish") && missBranch.contains("fetchTypecast"))
        assertTrue(missBranch.contains("tmp.renameTo(file)"))
        assertTrue(missBranch.contains("playCachedShort(file, speed)"))
        // 1.0.90 — 조기 리턴(TAIL_LEAD_MS) 제거, OnCompletionListener 에서 실제 재생이 끝난 뒤 resumeOnce()
        val playStart = sp.indexOf("private suspend fun playCachedShort(")
        val play = sp.substring(playStart, sp.indexOf("1.0.29 — API 음성(MP3/WAV) 재생", playStart))
        assertFalse("1.0.90 부터 TAIL_LEAD_MS 조기 리턴 타이머 없음", play.contains("TAIL_LEAD_MS"))
        assertTrue(play.contains("main.postDelayed(safety, ShortPhraseCache.PLAY_SAFETY_TIMEOUT_MS)"))
        assertTrue(play.contains("mp.setOnCompletionListener"))
        assertTrue(play.contains("resumeOnce()"))
    }

    // ─────────── ② 마이크 즉시 켜기 (게이트 생략 · 레코더 양보 · 지연 단축) ───────────

    @Test
    fun continuousCallSkipsSpeakerGateAndShortensDelays() {
        // 이미 능동 통화 중이면 화자 확인 게이트를 다시 열지 않는다 (평소 대기는 유지)
        assertFalse(VoiceSpeakerGate.shouldGateBeforeListen(filterEnabled = true, hasProfile = true, callActive = true))
        assertTrue(VoiceSpeakerGate.shouldGateBeforeListen(filterEnabled = true, hasProfile = true, callActive = false))
        assertFalse(VoiceSpeakerGate.shouldGateBeforeListen(filterEnabled = false, hasProfile = true, callActive = false))
        assertFalse(VoiceSpeakerGate.shouldGateBeforeListen(filterEnabled = true, hasProfile = false, callActive = false))

        // 고정 대기 축소
        assertEquals(65L, AlwaysOnVoiceService.CALL_START_RELEASE_DELAY_MS) // 1.0.80 — 마이크 인계 여유 65ms
        assertEquals(40L, AlwaysOnVoiceService.CALL_LISTEN_RESUME_DELAY_MS)
        assertEquals(120L, AlwaysOnVoiceService.RETRY_DELAY_CALL_FAILED_MS)
        assertTrue(AlwaysOnVoiceService.CALL_START_RELEASE_DELAY_MS < 90L)

        val svc = src("${voice}AlwaysOnVoiceService.kt")
        // 통화 중에는 awaitSpeakerGateIfNeeded 가 즉시 true → 매 턴 AudioRecord 를 두 번 열지 않는다
        val gateFn = svc.substring(svc.indexOf("private suspend fun awaitSpeakerGateIfNeeded(app: NexusApp): Boolean"), svc.indexOf("private suspend fun speakAndWait("))
        assertTrue(gateFn.contains("if (callActive) return true"))
        assertTrue(gateFn.contains("VoiceSpeakerGate.shouldGateBeforeListen(app.settings.voiceOnlyFilterEnabled, profile != null, callActive)"))
        // 상시 감시 AudioRecord 즉시 양보 신호
        assertTrue(svc.contains("fun releaseRecorderNow() {\n        releaseRecorder()\n    }"))
        assertTrue(svc.contains("fun yieldMicForListen() {\n            runningInstance?.releaseRecorderNow()\n        }"))
        // 실패 재시도 대기도 0.45초 → 0.12초
        val callFn = svc.substring(svc.indexOf("private suspend fun runVoiceCall("), svc.indexOf("private suspend fun awaitSpeakerGateIfNeeded("))
        assertFalse(callFn.contains("delay(450L)"))
        assertTrue(callFn.contains("delay(RETRY_DELAY_CALL_FAILED_MS)"))
        assertTrue(callFn.contains("delay(CALL_START_RELEASE_DELAY_MS)"))

        val main = src("${ui}MainActivity.kt")
        val sl = main.substring(main.indexOf("fun startListening()"), main.indexOf("fun stopListening()"))
        // listeningActive 선반영 + 서비스 레코더 즉시 해제
        val activeIdx = sl.indexOf("listeningActive = true")
        val yieldIdx = sl.indexOf("AlwaysOnVoiceService.yieldMicForListen()")
        val gateIdx = sl.indexOf("VoiceSpeakerGate.shouldGateBeforeListen(app.settings.voiceOnlyFilterEnabled, app.voiceProfile.hasProfile(), callActive.value || canAutoRestart())")
        assertTrue("listeningActive 선반영이 양보 신호보다 먼저", activeIdx in 0 until yieldIdx)
        assertTrue("양보 신호가 게이트 판단보다 먼저", yieldIdx < gateIdx)
        // 능동 통화·재청취에서는 게이트 없이 곧바로 speech.start()
        val fast = sl.substring(gateIdx, minOf(sl.length, gateIdx + 340))
        assertTrue(fast.contains("listening.value = true"))
        assertTrue(fast.contains("speech.start()"))
        assertTrue(fast.contains("return"))
        // 평소 대기(내 목소리만 듣기)는 기존 필터·게이트를 유지한다
        assertTrue(sl.contains("VoiceSpeakerGate.shouldFilter(app.settings.voiceOnlyFilterEnabled, app.voiceProfile.hasProfile())"))
        assertTrue(sl.contains("speakerGate.awaitMyVoice()"))
        assertTrue(sl.contains("VoiceSpeakerGate.Result.PASS"))
        assertTrue(sl.contains("if (!speech.isListeningOrStarting) speech.start()"))
        // 시작 실패(동기 onError)에도 듣는 중 상태가 남지 않는다
        assertTrue(main.contains("listening.value = false; listeningActive = false"))
        // SpeechRecognizer 미리 생성
        assertTrue(main.contains("runCatching { speech.prime() }"))

        val si = src("${voice}SpeechInput.kt")
        assertTrue(si.contains("fun prime()"))
        assertTrue(si.contains("if (sessionUsed) runCatching { recognizer.cancel() }"))
        assertTrue(si.contains("sessionUsed = true"))
        assertTrue(si.contains("sessionUsed = false"))
    }

    @Test
    fun speakAndWaitUsesShortPhraseCacheBeforeFallbackSay() {
        val svc = src("${voice}AlwaysOnVoiceService.kt")
        val sw = svc.substring(svc.indexOf("private suspend fun speakAndWait("), svc.indexOf("private suspend fun listenForCommand()"))
        assertTrue(sw.contains("val cachePrefix = ShortPhraseCache.prefixFor(text)"))
        assertTrue(sw.contains("app.speaker.sayShortCached(text, cachePrefix) { finish(true) }"))
        // 클라우드 TTS 를 못 쓰면 기존 say() 폴백 경로 그대로
        assertTrue(sw.contains("app.speaker.say(text, flush = true, onDone = { finish() })"))
        // 호출어 통화는 기존 speakAndWait(app, WAKE_REPLY) 를 그대로 쓴다 (캐시가 내부에서 처리)
        assertTrue(svc.contains("speakAndWait(app, ContinuousVoiceFlow.WAKE_REPLY)"))
        // AgentEngine 의 통화 FAST 응답이 태그 없이 와도 맥락 표정이 정해진다
        val engine = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
        assertTrue(engine.contains("mood = SpeakingMood.resolve(tagMood, clean)"))
    }

    // ─────────── ③ EMO 웃는 표정 제거 · 집중 찌푸림 ───────────

    @Test
    fun emoSmilingEyesAreRemovedToCalmDefault() {
        // 웃는 눈(반달·눈웃음·감은 웃음)을 쓰던 감정들은 이제 차분한 기본 눈이다
        val smiley = listOf(
            Mood.HAPPY, Mood.EXCITED, Mood.WELCOMING, Mood.TOUCHED, Mood.SHY, Mood.RELIEVED,
            Mood.GRATEFUL, Mood.SERENE, Mood.HARMONIOUS, Mood.COMPLETE, Mood.PROUD, Mood.CONFIDENT,
        )
        for (m in smiley) {
            val s = EmoRobotRenderer.targetShape(m)
            assertTrue("${m.name} 아랫눈꺼풀 웃음 굽힘 ${s.lowerBend}", s.lowerBend <= 0.05f)
            assertTrue("${m.name} 웃는 눈은 감지 않는다 (blink=${s.blink})", s.blink >= 0.99f)
            assertTrue("${m.name} lower=${s.lower}", s.lower in 0f..0.08f)
            assertTrue("${m.name} upperBend=${s.upperBend}", s.upperBend in -0.05f..0.08f)
            assertTrue("${m.name} corner=${s.corner}", s.corner <= 0.62f)
            val aspect = s.eyeW / s.eyeH
            assertTrue("${m.name} 기본 눈 비율 aspect=$aspect", aspect in 1.15f..1.34f)
            assertTrue("${m.name} 는 깜빡인다", EmoRobotRenderer.blinkable(m))
        }
        // 어떤 표정에도 눈웃음 굽힘(반달 눈)이 남아 있지 않다
        val limit = EmoRobotRenderer.SMILE_FREE_MAX_LOWER_BEND
        for (m in Mood.values()) {
            val s = EmoRobotRenderer.targetShape(m)
            assertTrue("${m.name} lowerBend=${s.lowerBend} > $limit", s.lowerBend <= limit)
        }
        // 1.0.18 기본 눈 비율·간격은 그대로 (누락 방지)
        val neutral = EmoRobotRenderer.neutralShape()
        assertEquals(1.25f, neutral.eyeW / neutral.eyeH, 0.02f)
        assertEquals(0.50f, neutral.corner, 0.001f)

        // 앱 캐릭터 입 리듬에서도 웃는 감정 전용 입 모양이 사라졌다
        val ch = src("${ui}Character.kt")
        assertFalse(ch.contains("mood == Mood.EXCITED || mood == Mood.HAPPY || mood == Mood.WELCOMING -> 0.12f"))
        // 렌더러의 들뜬 통통 튀기기(웃는 표정 전용) 제거
        val emo = src("${ui}EmoRobot.kt")
        assertFalse(emo.contains("Mood.HAPPY, Mood.WELCOMING, Mood.EXCITED -> 3.2f"))
        assertFalse(emo.contains("bob -= abs(sin(t * 7f))"))
    }

    @Test
    fun concentratingMoodsFrownInwardDistinctly() {
        val focus = listOf(Mood.THINKING, Mood.FOCUSED, Mood.WORKING, Mood.SCRUTINIZING, Mood.SERIOUS)
        for (m in focus) {
            assertTrue("${m.name} 는 집중 찌푸림 표정이다", EmoRobotRenderer.isConcentrating(m))
            val s = EmoRobotRenderer.targetShape(m)
            assertTrue("${m.name} upperTilt=${s.upperTilt} (안쪽이 아래로 기울어져야)", s.upperTilt >= 12f)
            assertTrue("${m.name} upper=${s.upper}", s.upper >= 0.20f)
            assertTrue("${m.name} frownStrength", EmoRobotRenderer.frownStrength(m) > 0f)
        }
        // 평소·말하기·밝은 감정은 찌푸리지 않는다
        for (m in listOf(Mood.IDLE, Mood.SPEAKING, Mood.HAPPY, Mood.WELCOMING, Mood.LISTENING)) {
            assertFalse("${m.name} 는 찌푸림 표정이 아니다", EmoRobotRenderer.isConcentrating(m))
            assertEquals(0f, EmoRobotRenderer.frownStrength(m), 0.0001f)
            assertTrue("${m.name} upperTilt=${EmoRobotRenderer.targetShape(m).upperTilt}", EmoRobotRenderer.targetShape(m).upperTilt <= 3f)
        }
        // THINKING 이 1.0.73 까지 0 이었던 기울기보다 뚜렷해졌고, 좌우 대칭(roll·dx 0)은 유지한다
        val think = EmoRobotRenderer.targetShape(Mood.THINKING)
        assertEquals(16f, think.upperTilt, 0.001f)
        assertEquals(0f, think.roll, 0.0001f)
        assertEquals(0f, think.dx, 0.0001f)

        // 찌푸림 강도에 따라 윗눈꺼풀 윗선(눈썹 라인)을 더 굵고 진하게 그린다
        val emo = src("${ui}EmoRobot.kt")
        assertTrue(emo.contains("val brow = frownStrength(mood)"))
        assertTrue(emo.contains("drawEye(canvas, lx, ey, hw, hh, sh.roll, l, m, gx, gy, sh.corner, dim, brow)"))
        assertTrue(emo.contains("rim.strokeWidth = m * (0.006f + 0.005f * brow)"))
        assertTrue(emo.contains("(78 + 130 * brow).toInt()"))
        // EmoFaceDriver 는 THINKING/FOCUSED 상태를 그대로 그린다
        val drv = EmoFaceDriver(Mood.THINKING)
        drv.mood = Mood.FOCUSED
        val st = drv.next(1f / 60f)
        assertEquals(Mood.FOCUSED, st.mood)
        assertNotNull(st.morph)
    }

    // ─────────── ④ 말할 때 문맥 기반 표정 ───────────

    @Test
    fun speakingMoodInferredFromAnswerContext() {
        // 기본 표정은 차분한 기본 눈(IDLE)
        assertEquals(Mood.IDLE, SpeakingMood.NEUTRAL)
        assertEquals(Mood.IDLE, SpeakingMood.infer("오늘 날씨가 맑아. 산책하기 좋은 날이야."))
        assertEquals(Mood.IDLE, SpeakingMood.infer(""))

        // 집중·계산·풀이 → 찌푸린 FOCUSED / THINKING
        assertEquals(Mood.FOCUSED, SpeakingMood.infer("계산해 보면 x는 4야. 공식을 정리하면 답은 4가 나와."))
        assertEquals(Mood.FOCUSED, SpeakingMood.infer("3 + 5 = 8 이니까 이 값이 정답이야."))
        assertEquals(Mood.THINKING, SpeakingMood.infer("그건 이렇게 하면 돼. 먼저 버튼을 누르고 다음 단계로 넘어가."))
        // 놀람·반전 → SURPRISED
        assertEquals(Mood.SURPRISED, SpeakingMood.infer("헐, 진짜?! 그건 예상 못 했는데!"))
        assertEquals(Mood.SURPRISED, SpeakingMood.infer("반전이 있어. 사실은 반대였어."))
        // 미안·아쉬움 → APOLOGETIC
        assertEquals(Mood.APOLOGETIC, SpeakingMood.infer("미안, 내가 잘못했어. 아쉽게도 이번엔 안 됐어."))
        // 궁금·질문(CURIOUS) → INTERESTED
        assertEquals(Mood.INTERESTED, SpeakingMood.infer("그게 궁금한데 왜 그런지 알려줄래?"))
        assertEquals(Mood.INTERESTED, SpeakingMood.infer("오늘 날씨 어때?"))
        // 단호·경고 → CAUTIOUS / SERIOUS
        assertEquals(Mood.CAUTIOUS, SpeakingMood.infer("조심해, 위험하니까 그건 하지 않는 게 좋아."))
        assertEquals(Mood.SERIOUS, SpeakingMood.infer("이건 반드시 지켜야 하고 절대 잊으면 안 돼."))
        // 고마움 → GRATEFUL (차분한 기본 눈)
        assertEquals(Mood.GRATEFUL, SpeakingMood.infer("도와줘서 정말 고마워."))
        // 태그·코드·대본은 문맥 판별에서 걷어 낸다
        val cleaned = SpeakingMood.cleanForContext("정답은 4야. [mood:SERIOUS]\n[tts_script]정답은 4야.[/tts_script]\n```kotlin\nval x = 1 + 2\n```")
        assertFalse(cleaned.contains("[mood:"))
        assertFalse(cleaned.contains("tts_script"))
        assertFalse(cleaned.contains("val x"))
        // 웃는 표정은 문맥 추론 결과로 절대 나오지 않는다
        val smileys = setOf(Mood.HAPPY, Mood.EXCITED, Mood.WELCOMING, Mood.TOUCHED, Mood.SHY, Mood.SERENE, Mood.HARMONIOUS)
        val samples = listOf(
            "정말 기뻐! 신나! 반가워!", "헐 대박!", "미안해", "계산하면 2야", "왜 그럴까?", "조심해 위험해",
            "고마워", "오늘 날씨 맑아", "안녕! 반가워", "축하해! 완료됐어",
        )
        for (s in samples) assertFalse("웃는 표정이 추론되면 안 된다: $s", SpeakingMood.infer(s) in smileys)

        // 태그가 있으면 태그가 우선이다
        assertEquals(Mood.SURPRISED, SpeakingMood.resolve(Mood.SURPRISED, "계산해 보면 답은 4야."))
        assertEquals(Mood.FOCUSED, SpeakingMood.resolve(null, "계산해 보면 답은 4야."))

        // CURIOUS·NEUTRAL 같은 별칭도 표정으로 받는다
        assertEquals(Mood.INTERESTED, Mood.fromName("CURIOUS"))
        assertEquals(Mood.IDLE, Mood.fromName("NEUTRAL"))
        assertEquals(Mood.IDLE, Mood.fromName("중립"))
    }

    @Test
    fun floatingIconAndCallScreenShowAnswerContextMoodWhileSpeaking() {
        // CaptionState 에 맥락 표정이 실린다
        val thinking = CaptionState(phase = CaptionPhase.THINKING, userText = "이거 계산해줘")
        val focused = ContinuousVoiceFlow.onAnswer(thinking, "계산해 보면 x는 4야.", Mood.FOCUSED)
        assertEquals(CaptionPhase.SPEAKING, focused.phase)
        assertEquals(Mood.FOCUSED, focused.mood)
        // mood 를 직접 안 넘기면 답변 문맥으로 고른다
        val surprised = ContinuousVoiceFlow.onAnswer(thinking, "헐, 진짜?! 그건 예상 못 했는데!")
        assertEquals(Mood.SURPRISED, surprised.mood)
        val plain = ContinuousVoiceFlow.onAnswer(thinking, "오늘 날씨가 맑아. 산책하기 좋은 날이야.")
        assertEquals(Mood.IDLE, plain.mood)
        val curious = ContinuousVoiceFlow.onAnswer(thinking, "궁금한 게 있는데 왜 그런지 알려줄래?")
        assertEquals(Mood.INTERESTED, curious.mood)
        // 다음 단계로 넘어가면 맥락 표정을 비운다 (듣기·생각·일시정지)
        assertNull(ContinuousVoiceFlow.onTtsDone(focused).mood)
        assertNull(ContinuousVoiceFlow.onFinalUser(focused, "다음 질문").mood)
        assertNull(ContinuousVoiceFlow.onPaused(focused).mood)
        assertNull(ContinuousVoiceFlow.onStreaming(thinking, "오늘은 맑고").mood)

        // 플로팅 패널: SPEAKING 단계는 답변 맥락 표정, THINKING 은 집중 찌푸림
        val ov = src("${voice}FloatingVoiceOverlay.kt")
        assertTrue(ov.contains("private var answerMood: Mood? = null"))
        assertTrue(ov.contains("CaptionPhase.SPEAKING -> answerMood ?: Mood.SPEAKING"))
        assertTrue(ov.contains("CaptionPhase.THINKING -> Mood.THINKING"))
        assertTrue(ov.contains("answerMood = state.mood"))
        assertTrue(ov.contains("orb.setExpression(mood, speaking = phase == CaptionPhase.SPEAKING, listening = phase == CaptionPhase.LISTENING)"))
        assertTrue("표정이 맥락에 따라 바뀌면 다시 적용한다", ov.contains("if (orbPhase == phase && orbMood == mood) return"))
        // EmoFaceView: 맥락 표정이어도 말하는 중이면 입이 말 리듬으로 움직인다
        val ch = src("${ui}Character.kt")
        assertTrue(ch.contains("fun setExpression(newMood: Mood, speechLevel: Float = 0f, listening: Boolean = false, level: Float = 0f, speaking: Boolean = false)"))
        assertTrue(ch.contains("val speak = if (speaking && speakingLevel <= 0f) 0.45f + 0.55f * abs(sin(t * 6.2832f)) else speakingLevel"))

        // 앱 전체 화면 통화도 말할 때 답변 맥락 표정을 쓴다
        val live = src("${ui}LiveCallScreen.kt")
        assertTrue(live.contains("speaking -> state.responseMood ?: Mood.SPEAKING"))

        // 서비스 통화 루프: AI 답변의 맥락 표정을 자막 상태(onAnswer)에 함께 넘긴다
        val svc = src("${voice}AlwaysOnVoiceService.kt")
        assertTrue(svc.contains("private data class AgentReply(val text: String, val mood: Mood? = null)"))
        assertTrue(svc.contains("ContinuousVoiceFlow.onAnswer(FloatingVoiceUi.state, reply.text.ifBlank { \"…\" }, reply.mood)"))
        assertTrue(svc.contains("val replyMood = if (st.responseMoodAt > moodAtStart) st.responseMood else null"))
        // AI 프롬프트의 표정 지침도 문맥 기준으로 바뀐다
        val prompt = src("src/main/java/com/nexus/agent/agent/Prompt.kt")
        val moodInstr = prompt.substring(prompt.indexOf("fun chatMoodInstruction()"), prompt.indexOf("fun chatMoodInstruction()") + 1200)
        assertTrue(moodInstr.contains("집중·계산·풀이는 FOCUSED·THINKING"))
        assertTrue(moodInstr.contains("놀람·반전은 SURPRISED"))
        assertTrue(moodInstr.contains("미안·아쉬움은 APOLOGETIC"))
        assertTrue(moodInstr.contains("궁금·질문은 INTERESTED(CURIOUS)"))
    }

    // ─────────── ⑤ 버전 74 / 1.0.74 ───────────

    @Test
    fun version74AndReadme() {
        val props = rootFile("version.properties").readText()
        assertTrue(props.contains("versionCode=129"))
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals(129, rootFile("version.properties").readLines().first { it.startsWith("versionCode=") }.substringAfter("=").trim().toInt())
        val gradle = rootFile("app/build.gradle.kts").readText()
        assertTrue(gradle.contains("versionName = \"1.0.\$buildVersionCode\""))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.74"))
        assertTrue(readme.contains("Version174Test.kt"))
        assertTrue(readme.contains("ShortPhraseCache"))
        assertTrue(readme.contains("shouldGateBeforeListen"))
        assertTrue(readme.contains("yieldMicForListen"))
        assertTrue(readme.contains("SpeakingMood"))
        assertTrue(readme.contains("## NOX 1.0.73"))
        assertTrue(readme.indexOf("## NOX 1.0.74") < readme.indexOf("## NOX 1.0.73"))
    }
}
