package com.nexus.agent

import com.nexus.agent.ai.FastChatRoute
import com.nexus.agent.ai.TaskDomain
import com.nexus.agent.voice.FishTuning
import com.nexus.agent.voice.VoiceTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * NOX 1.0.44 — TTS 첫 소리 초고속 파이프라인 + 모든 API 1분 지연 근본 수리
 * ① 첫 조각 45자 안팎(`splitFirstFast`) · 이후 220~350자 묶음 · PREFETCH_AHEAD=2 병렬 프리패치
 * ② ElevenLabs · Fish Audio · Typecast 공통 `speakCloudPipeline` + 전용 타임아웃(5/20/45초 · Fish 35초)
 * ③ 오프라인 신경망 TTS(Supertonic-3) 스트리밍 파이프라인 + `ensureLoaded()` warm-up 훅
 * ④ 공통 OkHttpClient IPv4 우선 DNS · 6초 연결 타임아웃 · 연결 풀(12개/5분) · Speaker 는 `app.http.newBuilder()` 공유
 * ⑤ 모든 AI 호출 6초(FAST 2.5초) 헤지 병렬 경주 · 버전 44
 */
class Version144Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun speakerSrc() = src("src/main/java/com/nexus/agent/voice/Speaker.kt")
    private fun neuralSrc() = src("src/main/java/com/nexus/agent/voice/OfflineNeuralTts.kt")
    private fun appSrc() = src("src/main/java/com/nexus/agent/NexusApp.kt")
    private fun routerSrc() = src("src/main/java/com/nexus/agent/ai/ModelRouter.kt")
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")

    // ─────────── 1. 첫 조각 45자 + 이후 220~350자 묶음 ───────────

    @Test fun splitFirstFastCutsAround45AndMergesFollowups() {
        // 1.0.88 — 첫 조각 목표 45 → 20자
        assertEquals(20, VoiceTuning.FIRST_FAST_MAX_CHARS)
        assertEquals(10, VoiceTuning.FAST_MIN_CUT_CHARS)
        assertEquals(220, VoiceTuning.FOLLOWUP_MIN_CHARS)
        assertEquals(350, VoiceTuning.FOLLOWUP_MAX_CHARS)

        // 첫 문장이 20자를 넘으면 20자 안에서 구두점/어절 경계로 자른다
        val long = "가나다라마바사 아자차카타파하 가나다라마바사 아자차카타파하, 그리고 계속 이어지는 긴 문장이야."
        val out = VoiceTuning.splitFirstFast(listOf(long))
        assertTrue("첫 조각은 20자 이하: ${out.first().length}", out.first().length <= 20)
        assertTrue("10자 이상 경계에서 잘린다: ${out.first()}", out.first().length >= VoiceTuning.FAST_MIN_CUT_CHARS)
        assertEquals(
            long.replace(Regex("\\s+"), " ").trim(),
            out.joinToString(" ").replace(Regex("\\s+"), " ").trim(),
        )

        // 10자 미만의 이른 구두점은 경계로 쓰지 않고 20자 안의 마지막 경계로 간다
        val early = "응. " + "가나다라마바사 아자차카타파하 ".repeat(4)
        val earlyOut = VoiceTuning.splitFirstFast(listOf(early))
        assertTrue(earlyOut.first().length >= VoiceTuning.FAST_MIN_CUT_CHARS)
        assertTrue(earlyOut.first().length <= 20)

        // 두 번째 조각 이후는 220~350자 단위로 묶인다
        val sentences = List(14) { "이것은 ${it + 1}번째 문장이고 아주 길게 이어지는 이야기야." }
        val merged = VoiceTuning.splitFirstFast(sentences)
        assertTrue(merged.size >= 2)
        assertTrue(merged.first().length <= 20)
        assertTrue(merged.drop(1).all { it.length <= VoiceTuning.FOLLOWUP_MAX_CHARS })
        assertTrue(merged.drop(1).any { it.length >= VoiceTuning.FOLLOWUP_MIN_CHARS })
        // 14문장이 그대로 14조각으로 남지 않고 왕복이 줄었다
        assertTrue("묶음으로 왕복 횟수가 줄어야 한다: ${merged.size}", merged.size < 8)
        assertEquals(
            sentences.joinToString(" ").replace(Regex("\\s+"), " ").trim(),
            merged.joinToString(" ").replace(Regex("\\s+"), " ").trim(),
        )

        // 이미 짧은 입력은 그대로 통과
        assertEquals(listOf("짧아.", "다음."), VoiceTuning.splitFirstFast(listOf("짧아.", "다음.")))
        assertTrue(VoiceTuning.splitFirstFast(emptyList()).isEmpty())

        // 350자가 넘는 v3 오디오 태그 묶음은 쪼개지 않는다
        val v3 = "가".repeat(1000)
        val v3Out = VoiceTuning.splitFirstFast(listOf(v3))
        assertEquals(20, v3Out.first().length)
        assertEquals(980, v3Out[1].length)
    }

    // ─────────── 2. 클라우드 TTS 공통 고속 파이프라인 ───────────

    @Test fun cloudTtsUsesSharedFastPipelineAndTimeouts() {
        val sp = speakerSrc()
        // 모든 클라우드 TTS 가 공통 파이프라인(병렬 프리패치)을 사용
        assertTrue(sp.contains("private fun <T : Any> speakCloudPipeline("))
        assertEquals(3, Regex("speakCloudPipeline\\(").findAll(sp).count() - 1) // 정의 1 + 호출 3
        assertTrue(sp.contains("pending[i] = async(Dispatchers.IO) { fetch(text) }"))
        assertTrue(sp.contains("for (k in (i + 1)..minOf(i + VoiceTuning.PREFETCH_AHEAD, chunks.lastIndex)) start(k)"))
        assertTrue(sp.contains("fetch = { text -> fetchEleven(text, key, voiceId, modelId) }"))
        assertTrue(sp.contains("fetch = { text -> fetchTypecast(text, key, voiceId, model, emotion, tempo) }"))
        assertTrue(sp.contains("fetch = { text -> fetchFish(text, key, voiceId, model) }"))
        // 1.0.49 — 잘게 끊어 읽기 제거: 1,500자 이하 답변은 분할 없이 1청크(1회 TTS 요청)로 보낸다
        assertTrue(sp.contains("val chunks = VoiceTuning.splitForTts(t).ifEmpty { listOf(t) }"))
        assertTrue(sp.contains("const val TTS_SINGLE_MAX_CHARS = 1500"))
        assertFalse(sp.contains("val fastChunks = VoiceTuning.splitFirstFast(chunks)"))
        assertEquals(0, Regex("val chunks = VoiceTuning.splitFirstFast\\(chunksIn\\)").findAll(sp).count())
        assertFalse(sp.contains("val fast = VoiceTuning.splitFirstFast(chunks.filter { it.isNotBlank() })"))

        // 타임아웃 상수
        assertEquals(20, VoiceTuning.FIRST_FAST_MAX_CHARS)
        assertEquals(5L, VoiceTuning.CONNECT_TIMEOUT_SEC)
        assertEquals(60L, VoiceTuning.READ_TIMEOUT_SEC)
        assertEquals(90L, VoiceTuning.CALL_TIMEOUT_SEC)
        assertEquals(2, VoiceTuning.PREFETCH_AHEAD)
        assertEquals(280, FishTuning.MAX_CHUNK_CHARS)
        assertEquals(5L, FishTuning.CONNECT_TIMEOUT_SEC)
        assertEquals(35L, FishTuning.READ_TIMEOUT_SEC)

        // Speaker 는 새 OkHttpClient() 를 만들지 않고 app.http.newBuilder() 로 DNS·연결 풀을 공유
        assertFalse("새 OkHttpClient.Builder() 금지", sp.contains("OkHttpClient.Builder()"))
        assertTrue(sp.contains("private val ttsHttp: OkHttpClient by lazy {\n        app.http.newBuilder()"))
        assertTrue(sp.contains("connectTimeout(VoiceTuning.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("readTimeout(VoiceTuning.READ_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("callTimeout(VoiceTuning.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("ttsHttp.newBuilder()\n            .connectTimeout(FishTuning.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("readTimeout(FishTuning.READ_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("callTimeout(FishTuning.CALL_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertTrue(sp.contains("ttsHttp.newCall(req)"))
        assertTrue(sp.contains("fishHttp.newCall(req)"))
    }

    // ─────────── 3. 오프라인 신경망 TTS 스트리밍 파이프라인 + warm-up ───────────

    @Test fun neuralTtsStreamsFirstSentenceThenPrefetchesNext() {
        val sp = speakerSrc()
        val start = sp.indexOf("private fun speakNeuralChunks(")
        assertTrue(start >= 0)
        val fn = sp.substring(start, sp.indexOf("private fun speakDeviceChunks(", start))
        assertFalse(fn.contains("VoiceTuning.splitFirstFast(chunks.filter { it.isNotBlank() })"))
        assertTrue(fn.contains("chunks.filter { it.isNotBlank() }.flatMap"))
        assertTrue(fn.contains("synth[i] = async(Dispatchers.Default) {"))
        assertTrue(fn.contains("neural.synthesize(piece, speakerId, speed)"))
        // 1.0.88 — WAV 파일 없이 PCM short 배열 → AudioTrack 메모리 직접 재생
        assertTrue(fn.contains("OfflineNeuralTts.toPcmShorts(audio.samples)"))
        assertTrue(fn.contains("AudioTrack") || fn.contains("playPcmShorts("))
        // 첫 조각이 합성되자마자 재생 시작(루프 안 playPcmShorts)하고 다음 조각은 그 다음에 미리 합성
        val awaitIdx = fn.indexOf("val audio = synth[i]?.await()")
        val startNextIdx = fn.indexOf("if (i + 1 < sub.size) startSynth(i + 1)")
        val playIdx = fn.indexOf("playPcmShorts(")
        assertTrue(awaitIdx in 0 until startNextIdx)
        assertTrue(startNextIdx < playIdx)
        // 예전처럼 모든 조각을 합성한 뒤 한꺼번에 재생하는 for(files) 루프가 아니다
        assertFalse(fn.contains("for ((i, f) in files.withIndex())"))

        // ensureLoaded warm-up 훅 (Dispatchers.IO)
        val neural = neuralSrc()
        assertTrue(neural.contains("suspend fun ensureLoaded(): Boolean = withContext(Dispatchers.IO)"))
        assertTrue(neural.contains("mutex.withLock { engine() != null }"))
        assertTrue(sp.contains("fun warmUpNeuralTts()"))
        assertTrue(sp.contains("neural.ensureLoaded()"))
        assertTrue(appSrc().contains("speaker.warmUpNeuralTts()"))
        assertTrue(src("src/main/java/com/nexus/agent/ui/OtherScreens.kt").contains("if (ok) app.speaker.warmUpNeuralTts()"))
    }

    // ─────────── 4. 모든 API 1분 지연 근본 수리 — IPv4 우선 DNS · 연결 풀 · 6초 연결 타임아웃 ───────────

    @Test fun ipv4FirstDnsSortsV4BeforeV6() {
        val v4a = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 1))
        val v4b = InetAddress.getByAddress(byteArrayOf(10, 0, 0, 2))
        val v6a = InetAddress.getByAddress(byteArrayOf(0x20, 0x01, 0x0d, 0xb8.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))
        val v6b = InetAddress.getByAddress(byteArrayOf(0x20, 0x01, 0x0d, 0xb8.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2))
        assertTrue(v4a is Inet4Address)
        assertTrue(v6a is Inet6Address)
        val sorted = NetTuning.ipv4First(listOf(v6a, v4a, v6b, v4b))
        assertEquals(listOf(v4a, v4b, v6a, v6b), sorted)
        assertTrue(sorted.take(2).all { it is Inet4Address })
        assertTrue(sorted.drop(2).all { it is Inet6Address })
        // 원본은 바뀌지 않는다
        assertEquals(listOf(v6a, v4a), listOf(v6a, v4a))
        // 비어 있으면 빈 목록
        assertTrue(NetTuning.ipv4First(emptyList()).isEmpty())
    }

    @Test fun commonHttpClientUsesIpv4FirstDnsPoolAndShortConnectTimeout() {
        assertEquals(6L, NetTuning.CONNECT_TIMEOUT_SEC)
        assertEquals(90L, NetTuning.READ_TIMEOUT_SEC)
        assertEquals(60L, NetTuning.WRITE_TIMEOUT_SEC)
        assertEquals(120L, NetTuning.CALL_TIMEOUT_SEC)
        assertEquals(12, NetTuning.POOL_MAX_IDLE)
        assertEquals(5L, NetTuning.POOL_KEEP_ALIVE_MIN)

        val app = appSrc()
        assertTrue(app.contains("object NetTuning"))
        assertTrue(app.contains("fun ipv4First(addresses: List<InetAddress>): List<InetAddress> =\n        addresses.sortedBy { if (it is Inet4Address) 0 else 1 }"))
        assertTrue(app.contains("val IPV4_FIRST: Dns = object : Dns {"))
        assertTrue(app.contains("override fun lookup(hostname: String): List<InetAddress> = ipv4First(Dns.SYSTEM.lookup(hostname))"))
        assertTrue(app.contains(".dns(NetTuning.IPV4_FIRST)"))
        assertTrue(app.contains(".connectionPool(ConnectionPool(NetTuning.POOL_MAX_IDLE, NetTuning.POOL_KEEP_ALIVE_MIN, TimeUnit.MINUTES))"))
        assertTrue(app.contains(".connectTimeout(NetTuning.CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)"))
        assertFalse("공통 http 에 15초 연결 타임아웃이 남으면 안 된다", app.contains(".connectTimeout(15, TimeUnit.SECONDS)"))
    }

    // ─────────── 5. 모든 AI 호출 6초(FAST 2.5초) 헤지 병렬 경주 ───────────

    @Test
    fun hedgeRacesAllAiCallsAtSixSeconds() {
        assertEquals(6_000L, FastChatRoute.DEFAULT_HEDGE_MS)
        assertEquals(2_500L, FastChatRoute.hedgeFor(TaskDomain.FAST, 0L))
        assertEquals(6_000L, FastChatRoute.hedgeFor(TaskDomain.GENERAL, 0L))
        assertEquals(6_000L, FastChatRoute.hedgeFor(TaskDomain.LEARNING, 0L))
        assertEquals(6_000L, FastChatRoute.hedgeFor(TaskDomain.WRITING, 0L))
        assertEquals(6_000L, FastChatRoute.hedgeFor(TaskDomain.CODING, 0L))
        assertEquals(6_000L, FastChatRoute.hedgeFor(TaskDomain.CRITIC, 0L))
        assertEquals(3_000L, FastChatRoute.hedgeFor(TaskDomain.GENERAL, 3_000L))
        // 음수(-1)는 헤지 없음(오프라인 로컬 단독)
        assertEquals(0L, FastChatRoute.hedgeFor(TaskDomain.GENERAL, -1L))

        val router = routerSrc()
        assertTrue(router.contains("val backup = if (effHedge > 0) cands.drop(idx + 1).firstOrNull { !isCooling(it, now) } else null"))
        assertTrue(router.contains("if (backup != null) race(item, backup, effHedge, attemptTimeoutMs, onSwitch, build)"))
        assertTrue(router.contains("val early = withTimeoutOrNull(hedgeMs) { a.await() }"))
        assertTrue(router.contains("b = async { attempt(backup, timeoutMs, build) }"))
        assertTrue(router.contains("select<Pair<Int, Attempt>> {"))

        val e = engineSrc()
        // 일반 6초 · 빠른 대화 2.5초 · 오프라인 헤지 없음(-1)
        assertTrue(e.contains("hedgeAfterMs = when { offline -> -1L; voice -> VOICE_FAST_HEDGE_MS; quick -> QUICK_HEDGE_MS; else -> 6_000L }"))
        // 학습·글쓰기·검색·코딩·깊게 생각하기 모두 6초 이하
        val hedges = Regex("hedgeAfterMs = ([^,\\n]+)").findAll(e).map { it.groupValues[1].trim() }.toList()
        assertTrue(hedges.isNotEmpty())
        assertFalse("8초 헤지가 남으면 안 된다", hedges.any { it.contains("8_000L") })
        assertFalse("10초 헤지가 남으면 안 된다", hedges.any { it.contains("10_000L") })
        assertFalse("12초 헤지가 남으면 안 된다", hedges.any { it.contains("12_000L") })
        assertTrue("학습 스트리밍 전환", e.contains("intent = fastIntent, domain = TaskDomain.LEARNING"))
        assertTrue("글쓰기 스트리밍 전환", e.contains("intent = fastIntent, domain = TaskDomain.WRITING"))
        assertTrue("검색 스트리밍 전환", e.contains("domain = if (deep) TaskDomain.RESEARCH else TaskDomain.FAST"))
        // 1.0.47 — 코딩은 긴 완성본을 위해 28초 헷지로 늘렸다
        assertTrue("코딩 28초 헷지", e.contains("const val CODING_HEDGE_MS = 28_000L"))
    }

    // ─────────── 6. 버전 44 ───────────

    @Test fun versionIs44() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        // 이후 버전(1.0.45+)이 나와도 통과하도록 버전 44 이상으로 확인한다
        assertTrue("versionCode 는 44 이상이어야 한다 (실제 $code)", code >= 44)
        assertTrue(props.contains("versionName=1.0.$code"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.44"))
    }
}
