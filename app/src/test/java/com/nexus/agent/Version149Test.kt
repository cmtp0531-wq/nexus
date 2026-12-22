package com.nexus.agent

import com.nexus.agent.agent.AgentTeamEngine
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.TeamPreset
import com.nexus.agent.agent.TeamStatus
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.IntentKind
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ai.PromptPurpose
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.data.Settings
import com.nexus.agent.ui.monotonicTyped
import com.nexus.agent.voice.LiveSpeech
import com.nexus.agent.voice.VoiceTuning
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.49 —
 * ① 실제 재생 시작 시점 기준 0ms 정밀 음성–타이핑 동기화 (spokenChars · mapSpokenToDisplay · monotonicTyped · finishedTyping)
 * ② 잘게 끊어 읽기 제거 → 1,500자 이하 1회 통째 읽기 (내용 누락 0 · 토큰/크레딧 절감)
 * ③ 다른 방으로 전환해도 작업이 취소되지 않고 배경에서 완료되어 원래 방에 저장 (에이전트 · 자동화)
 * ④ 다른 앱을 열어도 멈추지 않는 AgentWorkService (dataSync 포그라운드)
 * ⑤ 무응답 안전망(repliedThisTurn)
 * ⑥ 스트리밍 첫 토큰 이후 3분 타임아웃 (중간에 끊기지 않음)
 * ⑦ 이상한 태그·링크·표·수식 읽기 제거 (200자 한국어 문단 유지)
 * ⑧ ✨ 프롬프트 보조 + 목적별 프롬프트 차별화 + 2단계 협업 라우팅(RESEARCH)
 * ⑨ 버전 49
 */
class Version149Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun homeSrc() = src("src/main/java/com/nexus/agent/ui/HomeScreen.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun teamSrc() = src("src/main/java/com/nexus/agent/agent/AgentTeamEngine.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun manifestSrc() = src("src/main/AndroidManifest.xml")

    private val planJson =
        """{"directive":"자료 조사원은 최신 자료를 찾고, 보고서 작성자는 표로 정리하세요.","roles":[{"name":"총괄 기획자","kind":"planner","duty":"전체를 이끈다"},{"name":"자료 조사원","kind":"researcher","duty":"웹을 조사한다"},{"name":"보고서 작성자","kind":"creator","duty":"보고서를 쓴다"},{"name":"검증 비평가","kind":"critic","duty":"검토한다"}],"steps":["자료 조사원: 자료 검색","보고서 작성자: 초안 작성","검증 비평가: 검토"]}"""

    private fun quickReply(system: String, user: String): String = when {
        system.contains("3~4명의 전문 AI 에이전트 팀을 구성") -> planJson
        system.contains("검색어 한 줄만 출력") -> "테스트 검색어"
        system.contains("의 자료 조사원이다") -> "조사 정리: 테스트 자료 [1]."
        system.contains("의 검증·비평가다") -> "잘한 점: 근거가 있습니다.\n1. 수치를 표로 보강해 주세요.\n2. 출처를 확인해 주세요."
        system.contains("의 보고서 작성자이다") -> "보고서 초안입니다."
        system.contains("총괄 기획자다. 팀이 조사") -> "최종 결과입니다."
        else -> "확인했습니다."
    }

    // ─────────── 1. 실제 재생 위치 기반 음성–타이핑 동기화 ───────────

    @Test fun speechStartedAtOnlyRecordedAtActualPlaybackAndSpokenCharsTracksPosition() {
        val sp = speakerSrc()
        // 1.0.49 — 실제 첫 소리가 나는 순간에만 기록하는 헬퍼
        assertTrue(sp.contains("private val _speechStartedAt = MutableStateFlow(0L)"))
        assertTrue(sp.contains("val speechStartedAt: StateFlow<Long> = _speechStartedAt"))
        assertTrue(sp.contains("private fun markSpeechStarted()"))
        val markBody = sp.substring(sp.indexOf("private fun markSpeechStarted()"), sp.indexOf("private fun resetSpeechProgress()"))
        assertTrue(markBody.contains("if (_speechStartedAt.value <= 0L) _speechStartedAt.value = System.currentTimeMillis()"))

        // 진행 글자 수 · 전체 글자 수 상태
        assertTrue(sp.contains("private val _spokenChars = MutableStateFlow(0)"))
        assertTrue(sp.contains("val spokenChars: StateFlow<Int> = _spokenChars"))
        assertTrue(sp.contains("private val _speechTotalChars = MutableStateFlow(0)"))
        assertTrue(sp.contains("val speechTotalChars: StateFlow<Int> = _speechTotalChars"))

        // say()/sayAndWait() 초반의 성급한 시작 시각 기록 제거
        val sayBody = sp.substring(sp.indexOf("fun say(text: String"), sp.indexOf("private fun speakSystem("))
        assertFalse("say() 에서 재생 전에 speechStartedAt 을 찍으면 안 된다", sayBody.contains("_speechStartedAt.value"))
        assertTrue(sayBody.contains("_spokenChars.value = 0"))
        assertTrue(sayBody.contains("_speechTotalChars.value = t.length"))
        val sayAw = sp.substring(sp.indexOf("suspend fun sayAndWait"), sp.indexOf("fun stop()"))
        assertFalse("sayAndWait() 에서 재생 전에 speechStartedAt 을 찍으면 안 된다", sayAw.contains("_speechStartedAt.value"))

        // MediaPlayer: start() 직후 markSpeechStarted() + currentPosition/duration 비율 33ms 폴링
        val playBody = sp.substring(sp.indexOf("private suspend fun playFile"), sp.indexOf("private class LivePiece"))
        assertTrue(playBody.contains("start()"))
        assertTrue(playBody.contains("markSpeechStarted()"))
        assertTrue("실제 재생 start() 직후에만 시작 시각을 기록한다", playBody.indexOf("start()") < playBody.indexOf("markSpeechStarted()"))
        assertTrue(playBody.contains("mpRef.currentPosition"))
        assertTrue(playBody.contains("mpRef.duration"))
        assertTrue(playBody.contains("main.postDelayed(this, 33L)"))
        assertTrue(playBody.contains("baseChars + (chunkChars * ratio).toInt()"))

        // 기기 TTS: onStart 에서 시작 시각, onRangeStart 에서 completedChars + end, onDone 에서 완료 반영
        val listener = sp.substring(sp.indexOf("setOnUtteranceProgressListener"), sp.indexOf("scanSystemVoices()"))
        assertTrue(listener.contains("override fun onStart(utteranceId: String?)"))
        assertTrue(listener.contains("markSpeechStarted()"))
        assertTrue(listener.contains("override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int)"))
        assertTrue(listener.contains("val pos = meta.base + end"))
        assertTrue(listener.contains("val end = meta.base + meta.len"))

        // stop() / 발화 종료 시 0 리셋
        assertTrue(sp.contains("private fun resetSpeechProgress()"))
        val stopBody = sp.substring(sp.indexOf("fun stop()"), sp.indexOf("fun stop()") + 500)
        assertTrue(stopBody.contains("_speechStartedAt.value = 0L"))
        assertTrue(stopBody.contains("_spokenChars.value = 0"))
    }

    @Test fun mapSpokenToDisplayMapsActualPlaybackRatioToDisplayText() {
        val display = "가나다라마바사아자차" // 10글자
        // 소리가 아직 안 나왔으면 0글자
        assertEquals(0, LiveSpeech.mapSpokenToDisplay(display, 0, 100))
        // 절반 재생 → 화면 글자도 절반
        assertEquals(5, LiveSpeech.mapSpokenToDisplay(display, 50, 100))
        // 끝까지 재생 → 전체
        assertEquals(10, LiveSpeech.mapSpokenToDisplay(display, 100, 100))
        // spokenChars 가 totalSpeechChars 를 넘어가도 전체에서 멈춘다
        assertEquals(10, LiveSpeech.mapSpokenToDisplay(display, 120, 100))
        // TTS 가 마크다운·태그를 정리해 화면 본문과 길이가 달라도 비율로 정확히 매핑된다
        // 화면 100글자 · 실제 읽는 글자 80글자 · 40글자 재생 = 50%
        assertEquals(50, LiveSpeech.mapSpokenToDisplay("가".repeat(100), 40, 80))
        // totalSpeechChars 를 모르면(0) 발화가 시작된 것으로 보고 전체를 보여 준다
        assertEquals(10, LiveSpeech.mapSpokenToDisplay(display, 1, 0))
        // 보여 줄 문자열
        assertEquals("가나다라마", LiveSpeech.visibleBySpoken(display, 50, 100))
        assertEquals("", LiveSpeech.visibleBySpoken(display, 0, 100))
        assertEquals(display, LiveSpeech.visibleBySpoken(display, 100, 100))
    }

    @Test fun typingIsMonotonicAndNeverResetsAfterFinished() {
        // 1.0.49 — 타이핑 단조 증가 헬퍼: 뒤로 가지 않고 0 으로 초기화되지 않는다
        assertEquals(0, monotonicTyped(0, 0, 100))
        assertEquals(5, monotonicTyped(5, 3, 100))
        assertEquals(8, monotonicTyped(5, 8, 100))
        assertEquals(100, monotonicTyped(99, 150, 100))
        assertEquals(100, monotonicTyped(100, 0, 100))
        // 한 번 올라간 값은 어떤 입력에도 줄어들지 않는다
        var cur = 0
        for (target in listOf(3, 3, 0, 7, 2, 10, 4, 10)) {
            cur = monotonicTyped(cur, target, 10)
            assertTrue(cur >= 0)
        }
        assertEquals(10, cur)

        // HomeScreen: LaunchedEffect 키를 item.time 하나로 고정, 단조 증가만 허용, finishedTyping 기록
        val h = homeSrc()
        assertTrue(h.contains("internal fun monotonicTyped(current: Int, target: Int, max: Int = Int.MAX_VALUE): Int"))
        assertTrue(h.contains("internal val finishedTyping: MutableSet<String>"))
        assertTrue(h.contains("internal const val VOICE_SYNC_WAIT_MS = 5_000L"))
        assertTrue(h.contains("LaunchedEffect(item.time)"))
        assertFalse("typingEligible·voiceTyping 변화마다 재시작하면 typedChars 가 0 으로 초기화된다",
            h.contains("LaunchedEffect(item.time, typingEligible, voiceTyping)"))
        assertTrue(h.contains("typedChars = monotonicTyped(typedChars, target, displaySource.length)"))
        assertTrue(h.contains("finishedTyping.add(typingKey)"))
        assertTrue(h.contains("typingKey !in finishedTyping"))
        // 실제 재생 위치(spokenChars)를 비율 매핑해 따라간다
        assertTrue(h.contains("LiveSpeech.mapSpokenToDisplay("))
        assertTrue(h.contains("spk.speechStartedAt.value"))
        assertTrue(h.contains("spk.spokenChars.value"))
        // 소리 시작 전 최대 5초 대기 후 일반 타자 폴백
        assertTrue(h.contains("System.currentTimeMillis() + VOICE_SYNC_WAIT_MS"))
        assertTrue(h.contains("delay(Greetings.REPLY_TYPING_INTERVAL_MS)"))
        // 스트리밍 말풍선도 speaker.spokenChars 사용 (state.streamSpeechAt 추정 제거)
        assertTrue(h.contains("val speechStartAt by (appCtx?.speaker?.speechStartedAt"))
        assertTrue(h.contains("val spokenChars by (appCtx?.speaker?.spokenChars"))
        assertTrue(h.contains("LiveSpeech.visibleBySpoken(display, spokenChars, speechTotal)"))
    }

    // ─────────── 2. 잘게 끊어 읽기 제거 → 1,500자 이하 1회 통째 읽기 ───────────

    @Test fun answersUnder1500CharsAreSentAsSingleChunkWithoutLoss() {
        assertEquals(1500, VoiceTuning.TTS_SINGLE_MAX_CHARS)
        // 1,500자 이하 답변은 분할하지 않고 원문 그대로 1청크
        val short = "오늘 날씨가 정말 좋아요. 점심도 맛있게 먹었어요."
        assertEquals(listOf(short), VoiceTuning.splitForTts(short))
        val exact = "가".repeat(1500)
        assertEquals(1, VoiceTuning.splitForTts(exact).size)
        assertEquals(exact, VoiceTuning.splitForTts(exact).first())
        assertTrue(VoiceTuning.splitForTts("").isEmpty())
        assertTrue(VoiceTuning.splitForTts("   ").isEmpty())

        // 여러 문장으로 된 보통 답변(1,500자 이하)도 무조건 1회 요청
        val paragraph = "이것은 첫 번째 문장입니다. ".repeat(30).trim() // 13*30 = 390자
        assertTrue(paragraph.length < 1500)
        val single = VoiceTuning.splitForTts(paragraph)
        assertEquals("1,500자 이하 답변은 1청크로 분할 없이 전송해야 한다", 1, single.size)
        assertEquals("내용 누락 없이 원문 그대로", paragraph, single[0])

        // 1,500자 초과 초대형 답변만 문장 경계에서 1,500자 단위로 나눈다
        val huge = "이 문장은 아주 긴 보고서의 한 문장입니다. ".repeat(120).trim() // 20*120 = 2400자
        assertTrue(huge.length > 1500)
        val split = VoiceTuning.splitForTts(huge)
        assertTrue("초대형 답변은 여러 청크", split.size >= 2)
        assertTrue(split.all { it.length <= 1500 })
        split.dropLast(1).forEach { assertTrue("문장 경계에서 잘린다", it.endsWith(".")) }
        assertEquals("나눈 뒤에도 내용이 사라지지 않는다", huge.replace(Regex("\\s+"), " ").trim(), split.joinToString(" ").replace(Regex("\\s+"), " ").trim())

        // 문장 부호·공백이 전혀 없어도 1,500자 단위로 안전하게 자른다
        val noPunct = VoiceTuning.splitForTts("가".repeat(3200))
        assertEquals(3, noPunct.size)
        assertTrue(noPunct.all { it.length <= 1500 })
        assertEquals(3200, noPunct.sumOf { it.length })

        // Speaker: 1,500자 이하 1청크 통째 읽기 · 스트리밍 중 분할(sayAndWait) 제거
        val sp = speakerSrc()
        assertTrue(sp.contains("const val TTS_SINGLE_MAX_CHARS = 1500"))
        assertTrue(sp.contains("val chunks = VoiceTuning.splitForTts(t).ifEmpty { listOf(t) }"))
        assertFalse(sp.contains("val fastChunks = VoiceTuning.splitFirstFast(chunks)"))
        assertFalse(sp.contains("val chunks = VoiceTuning.splitFirstFast(chunksIn)"))

        val e = engineSrc()
        val streamBody = e.substring(e.indexOf("private suspend fun streamReply("), e.indexOf("private fun chatSystem("))
        assertFalse("스트리밍 중 잘게 끊어 읽지 않는다", streamBody.contains("sayAndWait"))
        assertFalse(streamBody.contains("LiveSpeech.takeSentence"))
        assertFalse(streamBody.contains("LiveSpeech.takeBulkChunk"))
        assertFalse(streamBody.contains("speaker.say"))
        val finStart = e.indexOf("private suspend fun finishChat(")
        val fin = e.substring(finStart, e.indexOf("// ─────────── 1.0.36: 피클식", finStart))
        assertTrue("응답 완료 후 최종 텍스트를 통째로 1회 say()", fin.contains("app.speaker.say(toSpeak, flush = true, onDone = { afterSpeech() })"))
        assertTrue(fin.contains("val speechText = VoiceTuning.stripForSpeech(speech)"))
        assertFalse("600자 잘림 제거", fin.contains("VOICE_CALL_MAX_CHARS else 600"))
        assertTrue(fin.contains("if (app.voiceCallActive) VoiceTuning.trimForSpeech(speechText, VoiceTuning.VOICE_CALL_MAX_CHARS) else speechText"))
    }

    // ─────────── 3. 다른 방으로 이동해도 백그라운드 작업 계속 ───────────

    @Test fun switchingRoomsKeepsRunningWorkAndSavesToOriginalRoom() = runBlocking {
        // AgentEngine 소스 불변식: 방 전환 시 취소하지 않고 방별 sessionJobs 로 관리
        val e = engineSrc()
        assertTrue(e.contains("private val sessionJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()"))
        assertFalse(e.contains("private fun cancelRunningForSwitch()"))
        for (fn in listOf("fun newSession(", "fun newLocalChat()", "fun switchSession(id: Long)")) {
            val i = e.indexOf(fn)
            assertTrue("$fn 존재", i > 0)
            val head = e.substring(i, i + 600)
            assertFalse("$fn 는 작업을 취소하면 안 된다", head.contains("cancelRunningForSwitch()"))
        }
        val stopBody = e.substring(e.indexOf("fun stop()"), e.indexOf("fun stop()") + 500)
        assertTrue("중지 버튼은 보고 있는 방의 작업만 취소", stopBody.contains("sessionJobs.remove(sid)"))
        assertTrue(stopBody.contains("running?.cancel(CancellationException(\"사용자가 중지함\"))"))
        // 백그라운드 결과는 원래 방에 upsertBackground 로 저장
        assertTrue(e.contains("store.upsertBackground(cur.copy(messages = (cur.messages + item).takeLast(200)))"))

        // AgentTeamEngine 소스 불변식: abortRunningForSwitch 제거 · 방별 teamJobs
        val team = teamSrc()
        assertFalse(team.contains("abortRunningForSwitch"))
        assertTrue(team.contains("private val teamJobs = java.util.concurrent.ConcurrentHashMap<Long, Job>()"))
        assertTrue(team.contains("private val teamTokens = java.util.concurrent.ConcurrentHashMap<Long, Long>()"))
        assertTrue(team.contains("teamJobs.remove(sid)?.cancel(CancellationException("))

        // 런타임: 자동화 방 A 가 실행 중일 때 방 B(이전 완료 방)를 열거나 새 방으로 전환해도
        //        방 A 작업이 취소되지 않고 끝까지 실행되어 방 A 세션에 최종 결과가 저장된다.
        val gate = CompletableDeferred<Unit>()
        val planStarted = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = AgentTeamEngine(
            llm = { system, user, _ ->
                if (user.contains("배경 목표") && system.contains("3~4명의 전문 AI 에이전트 팀을 구성")) {
                    planStarted.complete(Unit)
                    gate.await()
                    planJson
                } else quickReply(system, user)
            },
            search = { emptyList() },
            fetchPage = { "페이지 본문" },
            scope = scope,
        )
        // 방 B: 먼저 끝난 자동화 방
        val doneJob = engine.start("이전 목표", TeamPreset.RESEARCH)
        assertNotNull(doneJob)
        withTimeout(15_000L) { doneJob!!.join() }
        val doneSession = engine.state.value.session!!
        assertEquals(TeamStatus.DONE, doneSession.status)
        val doneMsgCount = doneSession.messages.size

        // 방 A: 계획 응답을 기다리며 실행 중
        val runJob = engine.start("배경 목표", TeamPreset.RESEARCH)
        assertNotNull(runJob)
        withTimeout(15_000L) { planStarted.await() }
        assertTrue(engine.state.value.running)
        val runId = engine.state.value.session!!.id

        // 방 B 로 전환해도 방 A 작업은 취소되지 않는다
        assertTrue(engine.openSession(doneSession.id))
        assertEquals(doneSession.id, engine.state.value.session?.id)
        assertFalse(engine.state.value.running)
        assertEquals(TeamStatus.RUNNING, engine.sessions.value.first { it.id == runId }.status)
        // 새 단톡방으로 전환해도 마찬가지
        engine.newSession()
        assertNull(engine.state.value.session)
        assertEquals(TeamStatus.RUNNING, engine.sessions.value.first { it.id == runId }.status)

        // 실행을 풀어 주면 방 A 가 배경에서 끝까지 완료되어 방 A 기록에 최종 결과가 남는다
        gate.complete(Unit)
        withTimeout(15_000L) { runJob!!.join() }
        delay(200)
        val finishedA = engine.sessions.value.first { it.id == runId }
        assertEquals(TeamStatus.DONE, finishedA.status)
        assertTrue("원래 방 기록에 최종 결과가 저장된다", finishedA.messages.any { it.content.contains("최종 결과") })
        // 방 B 는 그대로 (새 방 화면·다른 방 기록을 덮지 않는다)
        assertNull(engine.state.value.session)
        assertEquals(doneMsgCount, engine.sessions.value.first { it.id == doneSession.id }.messages.size)
    }

    // ─────────── 4. 다른 앱을 열어도 멈추지 않는 포그라운드 작업 서비스 ───────────

    @Test fun agentWorkServiceKeepsWorkAliveInBackground() {
        val manifest = manifestSrc()
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_DATA_SYNC"))
        assertTrue(manifest.contains("android:name=\".agent.AgentWorkService\""))
        assertTrue(manifest.contains("android:foregroundServiceType=\"dataSync\""))

        val service = src("src/main/java/com/nexus/agent/agent/AgentWorkService.kt")
        assertTrue(service.contains("class AgentWorkService : Service()"))
        assertTrue(service.contains("ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC"))
        assertTrue(service.contains("startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)"))
        assertTrue(service.contains("NotificationCompat.Builder(this, CHANNEL_ID)"))
        assertTrue(service.contains("setSilent(true)"))
        assertTrue(service.contains("runCatching"))
        assertTrue(service.contains("fun start(context: Context"))
        assertTrue(service.contains("fun stop(context: Context"))
        assertTrue(service.contains("AtomicInteger(0)"))

        val e = engineSrc()
        assertTrue(e.contains("AgentWorkService.start(app, \"답변 생성 중…\")"))
        assertTrue(e.contains("AgentWorkService.stop(app)"))
        val team = teamSrc()
        assertTrue(team.contains("onWorkStart = { AgentWorkService.start(app, \"자동화 작업 중…\") }"))
        assertTrue(team.contains("onWorkStop = { AgentWorkService.stop(app) }"))
    }

    // ─────────── 5. 무응답 안전망 (repliedThisTurn) ───────────

    @Test fun noResponseSafetyNetAlwaysAddsFallbackBubble() {
        val e = engineSrc()
        assertTrue(e.contains("private val repliedThisTurn = java.util.concurrent.ConcurrentHashMap<Long, Boolean>()"))
        assertTrue(e.contains("repliedThisTurn[sid] = true"))
        assertTrue(e.contains("val replied = repliedThisTurn[sid] == true"))
        assertTrue(e.contains("if (!replied && !cancelled)"))
        assertTrue(e.contains("응답을 받지 못했어. 다시 시도해 줘."))
        assertTrue(e.contains("addChat(ChatItem(Role.SYSTEM, msg))"))
        // 실패 사유 요약도 함께 남긴다
        assertTrue(e.contains("turnError = e.message ?: e.javaClass.simpleName"))
        assertTrue(e.contains("(\${reason.take(160)})"))
        // launchProcessing finally 안에서 안전망이 동작
        val lp = e.substring(e.indexOf("private fun launchProcessing("), e.indexOf("fun resendFailed("))
        assertTrue(lp.contains("finally {"))
        assertTrue(lp.contains("if (!replied && !cancelled)"))
        assertTrue(lp.contains("responseMood = Mood.APOLOGETIC"))
        assertTrue(lp.contains("running = false"))
    }

    // ─────────── 6. 스트리밍이 긴 답변 도중 끊기지 않음 (첫 토큰 후 3분) ───────────

    @Test fun streamingIsNotCutByShortAttemptTimeoutAfterFirstToken() {
        assertEquals(180_000L, com.nexus.agent.ai.FastChatRoute.STREAM_TOTAL_TIMEOUT_MS)
        val r = routerSrc()
        val body = r.substring(r.indexOf("private fun CoroutineScope.launchStreamRun("), r.indexOf("suspend fun stream("))
        // 예전: 스트리밍 전체를 attemptTimeoutMs 로 감싸 취소하던 withTimeout(effTimeout) 제거
        assertFalse("긴 답변 전체에 짧은 attemptTimeoutMs 를 걸면 안 된다", body.contains("withTimeout(effTimeout) {"))
        // 첫 토큰 전까지만 effTimeout, 이후 180초 전체 허용
        assertTrue(body.contains("val first = CompletableDeferred<Unit>()"))
        assertTrue(body.contains("val firstReady = withTimeoutOrNull(effTimeout) {"))
        assertTrue(body.contains("first.onAwait { true }"))
        assertTrue(body.contains("streamJob.onAwait { false }"))
        assertTrue(body.contains("withTimeoutOrNull(FastChatRoute.STREAM_TOTAL_TIMEOUT_MS) { streamJob.await() }"))
        assertTrue(body.contains("streamJob.cancel(CancellationException(\"첫 토큰"))
        assertTrue(body.contains("FastChatRoute.STREAM_TOTAL_TIMEOUT_MS = 180_000L") || r.contains("const val STREAM_TOTAL_TIMEOUT_MS = 180_000L"))

        // 토큰 한도: OpenAI 호환 16,384 · 학습/검색 8,192
        val llm = src("src/main/java/com/nexus/agent/ai/LlmClients.kt")
        assertFalse(llm.contains("coerceIn(64, 8192)"))
        assertTrue(llm.contains("coerceIn(64, 16384)"))
        assertTrue(Prompt.ModeTuning.forMode("learning").maxTokens >= 8192)
        assertTrue(Prompt.ModeTuning.forMode("search").maxTokens >= 8192)
        assertTrue(Prompt.ModeTuning.forMode("general").maxTokens >= 8192)
        assertTrue(Prompt.ModeTuning.forMode("writing").maxTokens >= 8192)
    }

    // ─────────── 7. 이상한 태그·기호·수식 읽기 제거 ───────────

    @Test
    fun speechCleanupDropsTagsLinksTablesMathButKeepsLongKoreanParagraph() {
        // 200자를 넘는 정상 한국어 문단이 코드로 오인되어 통째로 사라지지 않는다
        val longKo = "오늘 조사한 내용을 정리하면 다음과 같습니다. " + "이 문장은 정상적인 한국어 설명 문장이며 절대로 코드가 아닙니다. ".repeat(8)
        assertTrue(longKo.length > 200)
        val kept = VoiceTuning.stripForSpeech(longKo)
        assertTrue("200자 넘는 한국어 문단이 유지돼야 한다 (길이 ${kept.length})", kept.contains("정상적인 한국어 설명 문장"))
        assertTrue(kept.length > 200)

        // 표정·리액션 태그, [tts_script] 태그(닫히지 않은 열림 태그 포함), 리치 태그
        val noisy = "[mood:happy] 좋아! [react:👍] (mood:excited) <mood>smile</mood> {boxstart:제목}본문입니다.{/boxend} " +
            "[tts_script]대본[/tts_script] {quiz_mc}질문 | 보기 | 1 | 해설{/quiz_mc} {chart:bar:점수}국어:90 | 수학:80{/chart} " +
            "{widget:시뮬}<canvas></canvas>{/widget} 미완성 [tts_script]태그"
        val cleaned = VoiceTuning.stripForSpeech(noisy)
        listOf("[mood", "mood:", "[react", "react:", "<mood", "boxstart", "boxend", "quiz_mc", "chart", "widget", "tts_script", "[laughs]").forEach {
            assertFalse("음성에 '$it' 가 남으면 안 된다: $cleaned", cleaned.contains(it))
        }
        assertTrue(cleaned.contains("좋아!"))
        assertTrue(cleaned.contains("본문입니다."))

        // 마크다운 링크: 보여줄 글자만 남기고 URL·괄호 제거
        val link = VoiceTuning.stripForSpeech("자세한 내용은 [공식 문서](https://example.com/docs/guide) 에 있어요.")
        assertFalse(link.contains("http"))
        assertFalse(link.contains("("))
        assertTrue(link.contains("공식 문서"))
        assertTrue(link.contains("자세한 내용은"))

        // 표 구분선·파이프·장식 기호·백슬래시·LaTeX 블록
        val table = "| 항목 | 값 |\n| --- | --- |\n| 국어 | ★90점 |\n※ 참고 ~ ^ \\alpha"
        val tableOut = VoiceTuning.stripForSpeech(table)
        assertFalse(tableOut.contains("---"))
        assertFalse(tableOut.contains("|"))
        assertFalse(tableOut.contains("★"))
        assertFalse(tableOut.contains("※"))
        assertFalse(tableOut.contains("~"))
        assertFalse(tableOut.contains("^"))
        assertFalse(tableOut.contains("\\"))
        assertTrue(tableOut.contains("국어"))
        assertTrue(tableOut.contains("90점"))
        val latex = VoiceTuning.stripForSpeech("공식은 \$\$E = mc^2\$\$ 입니다.")
        assertFalse(latex.contains("$$"))
        assertFalse(latex.contains("mc"))
        assertTrue(latex.contains("공식은"))
        assertTrue(latex.contains("입니다"))

        // cleanText 도 같은 규칙을 적용한다
        val ct = VoiceTuning.cleanText("[mood:happy] [react:👍] [공식 문서](https://example.com) {boxstart}본문{/boxend} ★표")
        assertFalse(ct.contains("mood"))
        assertFalse(ct.contains("react"))
        assertFalse(ct.contains("http"))
        assertFalse(ct.contains("boxstart"))
        assertFalse(ct.contains("★"))
        assertTrue(ct.contains("공식 문서"))
        assertTrue(ct.contains("본문"))
        // 기존 오디오 태그 정책 유지
        assertEquals("안녕 반가워!", VoiceTuning.cleanText("안녕 [laughs] 반가워!"))
        assertEquals("안녕 [laughs] 반가워!", VoiceTuning.cleanText("안녕 [laughs] 반가워!", keepAudioTags = true))

        // 200자 잘림 조건이 소스에서 사라졌다
        val sp = speakerSrc()
        assertFalse(sp.contains("t.length > 200"))
    }

    // ─────────── 8. 프롬프트 보조 + 목적별 프롬프트 + 2단계 협업 라우팅 ───────────

    @Test fun promptAssistToggleAndPurposeSpecificPrompts() {
        // 기본값 true
        assertTrue(Settings.PROMPT_ASSIST_DEFAULT)
        val settings = src("src/main/java/com/nexus/agent/data/Settings.kt")
        assertTrue(settings.contains("var promptAssistEnabled: Boolean"))
        assertTrue(settings.contains("p.getBoolean(\"prompt_assist\", PROMPT_ASSIST_DEFAULT)"))
        // + 능력 시트와 설정 화면에 토글
        assertTrue(homeSrc().contains("app.settings.promptAssistEnabled"))
        assertTrue(homeSrc().contains("✨ 프롬프트 보조"))
        assertTrue(src("src/main/java/com/nexus/agent/ui/OtherScreens.kt").contains("s.promptAssistEnabled"))

        // 목적 판별 (초고속 로컬 규칙)
        assertEquals(PromptPurpose.CHAT, FastIntentRouter.classifyPurpose("안녕 모카 뭐해"))
        assertEquals(PromptPurpose.CODING, FastIntentRouter.classifyPurpose("파이썬 코드 짜줘"))
        assertEquals(PromptPurpose.WRITING, FastIntentRouter.classifyPurpose("개츠비 독후감 써줘"))
        assertEquals(PromptPurpose.LEARNING, FastIntentRouter.classifyPurpose("분수 개념부터 가르쳐줘"))
        assertEquals(PromptPurpose.RESEARCH, FastIntentRouter.classifyPurpose("AI 교육 시장 현황을 자세히 조사해줘"))
        // 명시적으로 켠 `+` 능력이 최우선
        assertEquals(PromptPurpose.RESEARCH, FastIntentRouter.classifyPurpose("아무 말", setOf("research")))

        // 목적별 프롬프트가 확연히 달라진다 (화면엔 원문 그대로, AI 요청만 보강)
        val chat = Prompt.enrichUserPrompt("안녕 모카", IntentKind.SMALL_TALK)
        val research = Prompt.enrichUserPrompt("AI 교육 시장 현황을 자세히 조사해줘", IntentKind.WORK)
        val coding = Prompt.enrichUserPrompt("파이썬 코드 짜줘", IntentKind.CODING)
        val writing = Prompt.enrichUserPrompt("개츠비 독후감 써줘", IntentKind.WRITING)
        val learning = Prompt.enrichUserPrompt("분수 개념부터 가르쳐줘", IntentKind.WORK)
        assertTrue(chat.contains("안녕 모카"))
        assertTrue(chat.contains(Prompt.FAST_CHAT_GUIDE))
        assertTrue(research.contains(Prompt.RESEARCH_REPORT_GUIDE))
        assertTrue(coding.contains(Prompt.CODING_OUTPUT_GUIDE))
        assertTrue(writing.contains(Prompt.WRITING_STYLE_GUIDE))
        assertTrue(learning.contains(Prompt.LEARNING_SOCRATIC_GUIDE))
        assertEquals(5, setOf(chat, research, coding, writing, learning).size)

        // RESEARCH 보고서 형식 강제: 4단 구조 + 비교표({chart}/| --- |)
        val guide = Prompt.RESEARCH_REPORT_GUIDE
        listOf("핵심 요약", "배경 및 상세 분석", "장단점·리스크", "출처 및 결론", "핵심 요약", "| --- |", "{chart").forEach {
            assertTrue("보고서 지침에 '$it' 포함", guide.contains(it))
        }
        // 일반 대화는 1~3문장 즉답
        assertTrue(Prompt.FAST_CHAT_GUIDE.contains("1~3문장"))
        // 2단계 협업 라우팅: RESEARCH 도메인 + 조사 특화 모델 우선
        val pro = ModelSkills.profile("gemini", "gemini-2.5-pro").score(TaskDomain.RESEARCH)
        val lite = ModelSkills.profile("gemini", "gemini-2.5-flash-lite").score(TaskDomain.RESEARCH)
        assertTrue("조사용으로 Gemini Pro 가 Flash-Lite 보다 우선돼야 한다 ($pro vs $lite)", pro > lite)
        val claude = ModelSkills.profile("anthropic", "claude-sonnet-4-5").score(TaskDomain.RESEARCH)
        assertTrue("Claude 도 자료조사 강점 ($claude)", claude >= ModelSkills.STRONG_LINE)

        val e = engineSrc()
        assertTrue(e.contains("turnPurpose = FastIntentRouter.classifyPurpose(goal, currentAbilities(), fastIntent)"))
        assertTrue(e.contains("if (turnPurpose == PromptPurpose.CHAT) fastIntent = IntentKind.SMALL_TALK"))
        assertTrue(e.contains("val actualDomain = if (chatDomain == TaskDomain.GENERAL && turnPurpose == PromptPurpose.CHAT"))
        assertTrue(e.contains("turnPurpose == PromptPurpose.RESEARCH"))
        assertTrue(e.contains("domain = if (deep) TaskDomain.RESEARCH else TaskDomain.FAST"))
        assertTrue(e.contains("Prompt.enrichUserPrompt(goal, fastIntent, currentAbilities())"))
        assertTrue(e.contains("Prompt.RESEARCH_REPORT_GUIDE"))
        assertTrue(e.contains("Prompt.purposeGuide(turnPurpose)"))
        assertTrue(e.contains("Prompt.LEARNING_SOCRATIC_GUIDE"))
        assertTrue(e.contains("Prompt.WRITING_STYLE_GUIDE"))
    }

    // ─────────── 9. 버전 49 ───────────

    @Test fun versionBumpedTo149() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(50, code)
        assertTrue(props.contains("versionName=1.0.50"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.49"))
        assertTrue(readme.contains("Version149Test.kt"))
        assertTrue(readme.contains("mapSpokenToDisplay"))
        assertTrue(readme.contains("splitForTts"))
        assertTrue(readme.contains("AgentWorkService"))
        assertTrue(readme.contains("repliedThisTurn"))
        assertTrue(readme.contains("enrichUserPrompt"))
    }
}
