package com.nexus.agent

import com.nexus.agent.agent.DiagnosticLog
import com.nexus.agent.agent.FrameDiff
import com.nexus.agent.agent.OcrLine
import com.nexus.agent.agent.Rgb
import com.nexus.agent.agent.ScreenChangeStore
import com.nexus.agent.agent.StepLatency
import com.nexus.agent.agent.TapCoordinateResolver
import com.nexus.agent.agent.UiControlPolicy
import com.nexus.agent.ai.ChainItem
import com.nexus.agent.ai.ErrType
import com.nexus.agent.ai.FastIntentRouter
import com.nexus.agent.ai.HealthCounts
import com.nexus.agent.ai.LlmException
import com.nexus.agent.ai.ModelHealthRegistry
import com.nexus.agent.ai.ModelHealthState
import com.nexus.agent.ai.ModelRole
import com.nexus.agent.ai.ModelRoutePlanner
import com.nexus.agent.ai.RouterReply
import com.nexus.agent.ai.isImmediateFallback
import com.nexus.agent.data.Settings
import com.nexus.agent.data.SettingsSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.123 — 녹화 상시 유지 · 속도↔정확도 슬라이더 · O(1) 모델 상태 머신(1000ms 목표) · 429 즉시 폴백 ·
 *               모서리 유리 굴절 · 구간별 지연 계측
 *
 *  · ① ScreenChangeStore.recordUnchangedFrames 연속 타임라인 · FrameFilter · OCR 변화 프레임 한정
 *  · ② ModelHealthRegistry 3상태(AVAILABLE/COOLDOWN/DISABLED) · EMA · 1000ms 목표 정렬 · 2500ms 강등 · 역할 폴백 · 500모델 성능
 *  · ③ UiControlPolicy — settleWaitMs(20↔110↔260) · allowBlindBatch(<0.35) · verifyClick(>=0.55) · 라우팅 비중
 *  · ④ Overlay — 가운데 상단 표정 알약 삭제 · TaskCornerGlass 네 모서리만 유리 굴절(블러 0 · 터치 통과)
 *  · ⑤ StepLatency 구간별 지연 + [느림] 태그 · 비블로킹 OCR · 429 즉시 폴백 · 프롬프트 상한
 *  · ⑥ 버전 1.0.123 · README · 런처 아이콘 불변식
 */
class Version1123Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun resFile(rel: String): File = listOf(File("src/main/res/$rel"), File("../app/src/main/res/$rel")).first { it.exists() }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Before
    fun setUp() {
        ScreenChangeStore.clear()
        ScreenChangeStore.recordUnchangedFrames = true
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        ScreenChangeStore.clear()
        ScreenChangeStore.recordUnchangedFrames = true
        DiagnosticLog.clear()
    }

    // ─────────── helpers ───────────

    private fun gridOf(w: Int, h: Int, cell: (x: Int, y: Int) -> Rgb): IntArray {
        val out = IntArray(w * h * 3)
        for (y in 0 until h) for (x in 0 until w) {
            val c = cell(x, y)
            val i = (y * w + x) * 3
            out[i] = c.r; out[i + 1] = c.g; out[i + 2] = c.b
        }
        return out
    }
    private fun uniform(r: Int, g: Int, b: Int, w: Int = 16, h: Int = 16): IntArray = gridOf(w, h) { _, _ -> Rgb(r, g, b) }
    private fun changedDiff(): FrameDiff {
        val prev = uniform(0, 0, 0)
        val curr = gridOf(16, 16) { x, y -> if (x < 8 && y < 8) Rgb(255, 255, 255) else Rgb(0, 0, 0) }
        return ScreenChangeStore.computeFrameDiff(prev, curr)
    }
    private fun zeroDiff(): FrameDiff = ScreenChangeStore.computeFrameDiff(uniform(10, 20, 30), uniform(10, 20, 30))

    private fun item(provider: String, model: String, vision: Boolean = false) = ChainItem(provider, model, vision = vision)

    // ─────────── ① 녹화 상시 유지 + 변화 없어도 계속 기록 ───────────

    @Test
    fun recordUnchangedFramesKeepsContinuousTimelineFor1123() {
        // 기본값은 true (연속 타임라인 유지)
        assertTrue(ScreenChangeStore.DEFAULT_RECORD_UNCHANGED)
        assertTrue(ScreenChangeStore.recordUnchangedFrames)
        assertEquals(120, ScreenChangeStore.MAX_FRAMES)
        assertEquals(2.0, ScreenChangeStore.CHANGE_THRESHOLD, 0.0001)

        // 변화 0% 프레임도 링 버퍼에 계속 기록된다 (OCR 줄은 빈 목록으로 강제)
        val zero = zeroDiff()
        val f1 = ScreenChangeStore.recordFrame(1000L, zero, byteArrayOf(1, 2), listOf(OcrLine("무시되어야 함", 0, 0, 10, 10)))
        assertNotNull(f1)
        assertFalse("변화 없는 프레임은 changed=false", f1!!.changed)
        assertTrue("변화 없는 프레임은 OCR 없음", f1.ocrLines.isEmpty())

        // 변화 프레임은 OCR 줄 포함
        val f2 = ScreenChangeStore.recordFrame(1050L, changedDiff(), ByteArray(0), listOf(OcrLine("확인", 10, 10, 50, 50)))
        assertNotNull(f2)
        assertTrue(f2!!.changed)
        assertEquals(listOf("확인"), f2.ocrLines.map { it.text })

        // 변화 0% 도 계속 쌓여 링 버퍼 상한 20 을 지킨다
        for (i in 0 until 5) ScreenChangeStore.recordFrame(2000L + i, zero)
        assertEquals(7, ScreenChangeStore.size())
        assertEquals("전체 기록 수", 7L, ScreenChangeStore.recordedCount())
        assertEquals("변화 프레임 수", 1L, ScreenChangeStore.changedFrameCount())

        // 필터 — 전체 기록 / 변화만 보기
        assertEquals(7, ScreenChangeStore.snapshot(ScreenChangeStore.FrameFilter.ALL).size)
        val changedOnly = ScreenChangeStore.snapshot(ScreenChangeStore.FrameFilter.CHANGED)
        assertTrue(changedOnly.all { it.changed })
        assertEquals("최근 기록 안에 변화 프레임 1건", 1, changedOnly.size)
        assertEquals("확인", changedOnly.first().ocrLines.first().text)
        assertEquals("변화만 보기", ScreenChangeStore.FrameFilter.CHANGED.ko)
        assertEquals("전체 기록", ScreenChangeStore.FrameFilter.ALL.ko)

        // 링 버퍼 상한 120건 유지 — 오래된 기록부터 밀려나고 전체 기록·변화 수 카운터는 계속 증가
        val extra = ScreenChangeStore.MAX_FRAMES + 10
        for (i in 0 until extra) ScreenChangeStore.recordFrame(3000L + i, zero)
        assertEquals(ScreenChangeStore.MAX_FRAMES, ScreenChangeStore.size())
        assertEquals((7 + extra).toLong(), ScreenChangeStore.recordedCount())
        assertEquals(1L, ScreenChangeStore.changedFrameCount())
        assertTrue("오래된 변화 프레임은 링 버퍼에서 밀려남", ScreenChangeStore.snapshot(ScreenChangeStore.FrameFilter.CHANGED).isEmpty())

        // recordUnchangedFrames = false → 변화 프레임만 기록 (기존 동작)
        ScreenChangeStore.clear()
        ScreenChangeStore.recordUnchangedFrames = false
        assertNull(ScreenChangeStore.recordFrame(3000L, zero))
        assertEquals(0, ScreenChangeStore.size())
        assertNotNull(ScreenChangeStore.recordFrame(3001L, changedDiff()))
        assertEquals(1, ScreenChangeStore.size())
        assertEquals(1L, ScreenChangeStore.changedFrameCount())
        assertEquals(1L, ScreenChangeStore.recordedCount())
        assertNull("기존 add() 는 recordUnchangedFrames 와 무관하게 변화 프레임만 저장", ScreenChangeStore.add(3002L, zero))
        ScreenChangeStore.recordUnchangedFrames = true
    }

    @Test
    fun toPromptSummaryIsChangedOnlyDedupedAndCappedFor1123() {
        // 변화 없는 프레임은 AI 요약에 들어가지 않는다
        ScreenChangeStore.recordFrame(1000L, zeroDiff())
        assertEquals("화면 변화 없음", ScreenChangeStore.toPromptSummary())

        // 같은 OCR 글자는 여러 프레임에 걸쳐 한 번만
        val d = changedDiff()
        ScreenChangeStore.recordFrame(2000L, d, ByteArray(0), listOf(OcrLine("검색", 0, 0, 10, 10), OcrLine("확인", 0, 0, 10, 10)))
        ScreenChangeStore.recordFrame(2100L, d, ByteArray(0), listOf(OcrLine("검색", 0, 0, 10, 10), OcrLine("취소", 0, 0, 10, 10)))
        val summary = ScreenChangeStore.toPromptSummary(3)
        assertEquals(1, Regex("\"검색\"").findAll(summary).count())
        assertTrue(summary.contains("\"확인\""))
        assertTrue(summary.contains("\"취소\""))
        assertTrue(summary.lines().first().startsWith("[화면 변화 저장소] 최근 2건 / 전체 2건"))

        // 아주 긴 OCR 글자들이 붙어도 MAX_SUMMARY_CHARS 상한을 넘지 않는다
        ScreenChangeStore.clear()
        for (i in 0 until 5) {
            val lines = (0 until 24).map { OcrLine("아주긴글자$i-$it-" + "가".repeat(40), 0, 0, 10, 10) }
            ScreenChangeStore.recordFrame(3000L + i, d, ByteArray(0), lines)
        }
        val big = ScreenChangeStore.toPromptSummary(5)
        assertTrue("요약 상한: ${big.length}", big.length <= ScreenChangeStore.MAX_SUMMARY_CHARS)
        assertEquals(600, ScreenChangeStore.MAX_SUMMARY_CHARS)
    }

    @Test
    fun screenCaptureStreamKeepsRecordingAndCountersFor1123() {
        val stream = mainSrc("agent/ScreenCaptureStream.kt")
        // 변화 없어도 계속 캡처/모니터링 — 카운터 지속 갱신
        assertTrue(stream.contains("totalCapturedFrames"))
        assertTrue(stream.contains("lastCaptureAtMs"))
        assertTrue(stream.contains("fun capturedFrames(): Long = totalCapturedFrames"))
        assertTrue(stream.contains("fun lastCaptureAt(): Long = lastCaptureAtMs"))
        assertTrue(stream.contains("fun isRecording(): Boolean"))
        assertTrue(stream.contains("totalCapturedFrames++"))
        assertTrue(stream.contains("lastCaptureAtMs = now"))
        // 변화 없음 → 버리지 않고 recordFrame 으로 기록
        assertTrue(stream.contains("ScreenChangeStore.recordFrame(now, diff, thumb, emptyList())"))
        assertTrue(stream.contains("ScreenChangeStore.recordFrame(now, zero, encodeThumbnail(frame), emptyList())"))
        // OCR 은 변화 프레임에서만 + 백그라운드 OCR 스레드 (캡처 스레드 비블로킹)
        assertTrue(stream.contains("private fun needsOcr(diff: FrameDiff): Boolean"))
        assertTrue(stream.contains("if (diff.diffPercent < ScreenChangeStore.CHANGE_THRESHOLD) return false"))
        assertTrue(stream.contains("nox-screen-ocr"))
        assertTrue(stream.contains("ocrWorker"))
        assertTrue(stream.contains("ScreenChangeStore.add(System.currentTimeMillis(), diff, thumb, ocr)"))
        assertFalse("변화 없으면 즉시 return 하던 기존 코드 제거", stream.contains("똑같은 화면 — OCR·저장 안 함"))
    }

    @Test
    fun frameViewerHasFilterChipsAndRecordingStatusFor1123() {
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("ScreenChangeStore.FrameFilter.values().forEach"))
        assertTrue(hub.contains("nox_frames_filter_\${f.name.lowercase()}"))
        assertTrue(hub.contains("nox_frames_status"))
        assertTrue(hub.contains("수신 \${capturedFrames}프레임 · 변화 \${framesChanged}건 · \${if (recording) \"녹화 중\" else \"녹화 중지\"}"))
        assertTrue(hub.contains("ScreenChangeStore.snapshot().filter { frameFilter.matches(it) }"))
        assertTrue(hub.contains("ScreenChangeStore.changedFrameCount()"))
        assertTrue(hub.contains("ScreenCaptureStream.capturedFrames()"))
        assertTrue(hub.contains("ScreenCaptureStream.running.collectAsState()"))
        assertTrue(hub.contains("if (!f.changed) Badge(\"변화 없음\""))
    }

    // ─────────── ② ModelHealthRegistry O(1) 3상태 상태 머신 ───────────

    @Test
    fun healthRegistryThreeStatesCooldownDisabledAndExpiryFor1123() {
        var now = 1_000_000L
        val reg = ModelHealthRegistry { now }
        val pro = "gemini/gemini-pro-latest"
        val flash = "gemini/gemini-flash-latest"
        val groq = "groq/openai/gpt-oss-120b"
        reg.ensure(pro, ModelRole.SMART, 0)
        reg.ensure(flash, ModelRole.BALANCED, 1)
        reg.ensure(groq, ModelRole.FAST, 2)

        // 초기: 전부 AVAILABLE
        assertEquals(ModelHealthState.AVAILABLE, reg.stateOf(pro))
        assertEquals(HealthCounts(3, 0, 0), reg.counts())

        // 429 한도 → 0ms 즉시 COOLDOWN 마킹 (네트워크 호출 없이 O(1) 로 건너뜀)
        val until = reg.onRateLimit(pro, retryAfterSec = 30L)
        assertEquals(now + 30_000L, until)
        assertEquals(ModelHealthState.COOLDOWN, reg.stateOf(pro))
        assertFalse(reg.isAvailable(pro))
        assertTrue(reg.isBlocked(pro))
        // 지금까지 30초 동안 다시 부르지 않고, 다른 역할의 AVAILABLE 로 즉시 폴백
        assertEquals(flash, reg.pick(ModelRole.SMART))
        assertEquals(groq, reg.pick(ModelRole.FAST))

        // 만료 시 자동 AVAILABLE 복귀
        now += 29_999L
        assertFalse(reg.isAvailable(pro))
        now += 1L
        assertEquals(ModelHealthState.AVAILABLE, reg.stateOf(pro))
        assertEquals(pro, reg.pick(ModelRole.SMART))

        // Retry-After 없는 분당 한도 → 짧은 기본 쿨다운 (15~60초 범위)
        val untilDefault = reg.onRateLimit(pro)
        val cd = untilDefault - now
        assertTrue("분당 한도 기본 쿨다운 15~60초: $cd", cd in 15_000L..60_000L)
        assertEquals(setOf(pro), reg.rateLimitedKeys())

        // 일 한도 → 최소 10분 이상 (다음 리셋까지)
        now += 1_000L
        val dailyUntil = reg.onRateLimit(flash, daily = true)
        assertTrue("일 한도 쿨다운 >= 10분", dailyUntil - now >= ModelHealthRegistry.DAILY_LIMIT_MIN_COOLDOWN_MS)

        // 404 → DISABLED (영구 제외). 시간이 지나도 다시 검토·호출하지 않는다
        val rec = reg.onFailure(pro, ErrType.NOT_FOUND)
        assertEquals(ModelHealthState.DISABLED, rec.state)
        now += 10 * 24 * 60 * 60_000L
        assertEquals("설정 변경 전까지 영구 제외", ModelHealthState.DISABLED, reg.stateOf(pro))
        assertFalse("DISABLED 모델은 절대 pick 되지 않는다", reg.pick(ModelRole.SMART) == pro)
        // 설정(키·모델 목록)이 바뀌면 DISABLED → AVAILABLE
        assertTrue(reg.onConfigChanged() >= 1)
        assertEquals(ModelHealthState.AVAILABLE, reg.stateOf(pro))

        // 인증·키 없음도 DISABLED
        assertEquals(ModelHealthState.DISABLED, reg.onFailure(groq, ErrType.AUTH).state)
        assertEquals(ModelHealthState.DISABLED, reg.onFailure(flash, ErrType.NO_KEY).state)

        // 요약 문자열 형식
        reg.ensure(flash, ModelRole.BALANCED, 1)
        now += 1_000L
        val summary = reg.summary()
        assertTrue(summary, Regex("모델 건강: 가능 \\d+ / 대기 \\d+ / 제외 \\d+").matches(summary))
    }

    @Test
    fun healthRegistryLatencyEmaTarget1000AndSlowDemotionFor1123() {
        var now = 5_000_000L
        val reg = ModelHealthRegistry { now }
        val fastModel = "groq/fast-model"
        val unknownModel = "gemini/unknown-model"
        val slowModel = "gemini/very-slow-model"
        reg.ensure(fastModel, ModelRole.FAST, 5)
        reg.ensure(unknownModel, ModelRole.FAST, 0)
        reg.ensure(slowModel, ModelRole.FAST, 1)

        // EMA: 첫 800ms → 800, 다음 1200ms → (800*3+1200)/4 = 900
        reg.onSuccess(fastModel, 800L)
        assertEquals(800L, reg.record(fastModel)!!.avgLatencyMs)
        assertEquals(1, reg.record(fastModel)!!.samples)
        reg.onSuccess(fastModel, 1200L)
        assertEquals(900L, reg.record(fastModel)!!.avgLatencyMs)
        assertEquals(2, reg.record(fastModel)!!.samples)

        // 실측 > 2500ms 느린 모델은 강등
        reg.onSuccess(slowModel, 2_800L)
        reg.onSuccess(slowModel, 3_000L)
        assertTrue(reg.isSlow(slowModel))
        assertTrue("2500ms 초과는 느림", reg.record(slowModel)!!.avgLatencyMs > ModelHealthRegistry.SLOW_LATENCY_MS)

        // 정렬: 실측 <=1000ms 빠른 모델 최우선 → 측정 전 → 실측 >2500ms 느린 모델 맨 뒤 (우선순위와 무관)
        val ordered = reg.orderForTarget(listOf(slowModel, unknownModel, fastModel), { it })
        assertEquals(listOf(fastModel, unknownModel, slowModel), ordered)
        assertEquals(0, reg.rankOf(fastModel))
        assertEquals(1, reg.rankOf(unknownModel))
        assertEquals(3, reg.rankOf(slowModel))

        // pick 도 실측 빠른 모델 최우선 (측정 전 모델이 우선순위 0 이어도)
        assertEquals(fastModel, reg.pick(ModelRole.FAST))
        // 빠른 모델이 쿨다운이면 느린 모델이라도 그때만 사용
        reg.onRateLimit(fastModel, retryAfterSec = 30L)
        val fallback = reg.pick(ModelRole.FAST)
        assertEquals("빠른 AVAILABLE 이 없을 때만 느린 모델", unknownModel, fallback)
        reg.onRateLimit(unknownModel, retryAfterSec = 30L)
        assertEquals("빠른·보통이 모두 없으면 느린 모델", slowModel, reg.pick(ModelRole.FAST))
        assertEquals(1000L, ModelHealthRegistry.LATENCY_TARGET_MS)
        assertEquals(2500L, ModelHealthRegistry.SLOW_LATENCY_MS)
        assertTrue(ModelHealthRegistry.SLOW_PENALTY_MS >= 5000L)
    }

    @Test
    fun healthRegistryRoleBucketsAndAllCoolingWaitFor1123() {
        var now = 9_000_000L
        val reg = ModelHealthRegistry { now }
        val smart = "gemini/gemini-pro-latest"
        val balanced = "gemini/gemini-flash-latest"
        val fast = "groq/llama-3.3-70b"
        // 역할 추론
        assertEquals(ModelRole.SMART, ModelHealthRegistry.roleFor("gemini", "gemini-2.5-pro"))
        assertEquals(ModelRole.SMART, ModelHealthRegistry.roleFor("anthropic", "claude-sonnet-5-5"))
        assertEquals(ModelRole.BALANCED, ModelHealthRegistry.roleFor("gemini", "gemini-2.5-flash"))
        reg.ensure(smart, ModelRole.SMART, 0)
        reg.ensure(balanced, ModelRole.BALANCED, 1)
        reg.ensure(fast, ModelRole.FAST, 2)

        // 같은 역할(SMART)이 쿨다운이면 다른 역할(BALANCED → FAST)로 즉시 폴백
        reg.onRateLimit(smart, retryAfterSec = 20L)
        assertEquals(balanced, reg.pick(ModelRole.SMART))
        reg.onRateLimit(balanced, retryAfterSec = 10L)
        assertEquals(fast, reg.pick(ModelRole.SMART))
        reg.onRateLimit(fast, retryAfterSec = 5L)
        assertNull(reg.pick(ModelRole.SMART))

        // 전부 COOLDOWN — 가장 빨리 풀리는 untilMs 와 available 여부
        assertFalse(reg.hasAvailable(now))
        assertEquals(now + 5_000L, reg.soonestCooldownUntil(now))
        assertEquals(3, reg.counts(now).cooldown)
        assertTrue(reg.coolingKeys(now).containsAll(setOf(smart, balanced, fast)))

        // 만료되면 자동 복귀
        now += 5_000L
        assertTrue(reg.hasAvailable(now))
        assertEquals(fast, reg.pick(ModelRole.SMART))
    }

    @Test
    fun healthRegistry500ModelsIsFastFor1123() {
        var now = 12_000_000L
        val reg = ModelHealthRegistry { now }
        val roles = ModelRole.values()
        val keys = (0 until 500).map { "prov${it % 25}/model-$it" }
        keys.forEachIndexed { i, k -> reg.ensure(k, roles[i % roles.size], i) }
        assertEquals(500, reg.size())

        // 절반 가까이 실측 응답속도 기록 (일부는 느린 모델 >2500ms), 100개 쿨다운, 20개 DISABLED
        for (i in 0 until 250) reg.onSuccess(keys[i], if (i % 10 == 0) 3_200L else 300L + (i % 700))
        for (i in 250 until 350) reg.onRateLimit(keys[i], retryAfterSec = 30L)
        for (i in 350 until 370) reg.onFailure(keys[i], ErrType.NOT_FOUND)
        now += 1_000L

        val blocked = reg.coolingKeys(now) + reg.disabledKeys(now)
        val exclude = setOf(keys[1], keys[2], keys[3])

        // 수천 회 즉시 선택이 수 ms~수십 ms 안에 끝난다 (500개 전수 재검토 없음)
        val t0 = System.nanoTime()
        var last: String? = null
        var count = 0
        repeat(5000) { r ->
            val role = roles[r % roles.size]
            val k = reg.pick(role, exclude, now)
            if (k != null) { count++; last = k }
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
        assertEquals(5000, count)
        assertNotNull(last)
        assertTrue("500모델 5000회 선택이 수십 ms 이내여야 한다: ${elapsedMs}ms", elapsedMs < 250L)
        assertFalse("블록된 모델은 절대 선택하지 않는다", last in blocked)
        assertFalse("exclude 모델은 선택하지 않는다", last in exclude)
        // 실측 <=1000ms 빠른 모델이 측정 전·느린 모델보다 먼저 뽑힌다
        val pickFast = reg.pick(ModelRole.FAST, emptySet(), now)!!
        val picked = reg.record(pickFast)!!
        val anyFastAvailable = keys.any { k ->
            val r = reg.record(k)
            r != null && r.role == ModelRole.FAST && r.state == ModelHealthState.AVAILABLE && r.samples > 0 && r.avgLatencyMs <= ModelHealthRegistry.LATENCY_TARGET_MS
        }
        if (anyFastAvailable && picked.samples > 0) {
            assertTrue("빠른 모델이 있으면 느린 모델을 뽑지 않는다", picked.avgLatencyMs <= ModelHealthRegistry.SLOW_LATENCY_MS)
        }
    }

    // ─────────── ②-b 429 즉시 폴백 · 상위 모델 한도 자동 캐스케이드 ───────────

    @Test
    fun rateLimitImmediateFallbackCascadeSourceFor1123() {
        // 순수 cascade 헬퍼 — 한도 걸린 모델을 빼고 다음 순위 순서 유지
        val pro = item("gemini", "gemini-2.5-pro", true)
        val claude = item("anthropic", "claude-sonnet-5-5", true)
        val flash = item("gemini", "gemini-2.5-flash", true)
        val groq = item("groq", "openai/gpt-oss-120b")
        val cands = listOf(pro, claude, flash, groq)
        assertEquals(listOf(claude, flash, groq), ModelRoutePlanner.cascadeWithout(cands, setOf(pro.key)))
        assertEquals(cands, ModelRoutePlanner.cascadeWithout(cands, emptySet()))
        assertEquals(claude, ModelRoutePlanner.nextAvailable(cands, setOf(pro.key)))
        assertNull(ModelRoutePlanner.nextAvailable(listOf(pro), setOf(pro.key)))

        // 429/한도·인증·키 없음은 같은 모델 재시도 없이 즉시 폴백 대상
        val rate = LlmException(ErrType.RATE_LIMIT, "429")
        val daily = LlmException(ErrType.DAILY_LIMIT, "quota")
        val server = LlmException(ErrType.SERVER, "500")
        assertTrue(isImmediateFallback(rate))
        assertTrue(isImmediateFallback(daily))
        assertTrue(isImmediateFallback(LlmException(ErrType.AUTH, "401")))
        assertTrue(isImmediateFallback(LlmException(ErrType.NO_KEY, "no key")))
        assertFalse(isImmediateFallback(server))

        // RouterReply 에 한도로 건너뛴 모델 목록이 실린다
        val reply = RouterReply("ok", claude, 520L, emptyList())
        assertTrue(reply.rateLimited.isEmpty())
        val limited = RouterReply("ok", claude, 520L, listOf("gemini-pro-latest: 잠시 요청이 몰림"), rateLimited = listOf("gemini-pro-latest"))
        assertEquals(listOf("gemini-pro-latest"), limited.rateLimited)

        // ModelRouter: 상태 머신 · excludeModels · 429 즉시 쿨다운 · 대기 라운드 제거
        val router = mainSrc("ai/ModelRouter.kt")
        assertTrue(router.contains("val health = ModelHealthRegistry()"))
        assertTrue(router.contains("fun healthSummary(now: Long = System.currentTimeMillis()): String = health.summary(now)"))
        assertTrue(router.contains("fun rateLimitedKeys(now: Long = System.currentTimeMillis()): Set<String> = health.rateLimitedKeys(now)"))
        assertTrue(router.contains("health.onFailure(item.key, type, cooldownMs = cd, retryAfterSec = retryAfterSec, now = now)"))
        assertTrue(router.contains("health.onSuccess(item.key, ms)"))
        assertTrue(router.contains("ModelRoutePlanner.cascadeWithout(cands, excludeModels)"))
        assertTrue(router.contains("excludeModels: Set<String> = emptySet()"))
        assertTrue(router.contains("latencyTargetMs: Long? = null"))
        assertTrue(router.contains("val health = ModelHealthRegistry()"))
        assertTrue(router.contains("!health.isAvailable(item.key, now) ||"))
        assertTrue(router.contains("val attemptTimeoutMs = if (latencyTargetMs != null) minOf(attemptTimeoutMs, FAST_GUARD_TIMEOUT_MS) else attemptTimeoutMs"))
        assertTrue(router.contains("const val FAST_GUARD_TIMEOUT_MS = 4_500L"))
        assertTrue(router.contains("const val ALL_COOLDOWN_MAX_WAIT_MS = 15_000L"))
        assertTrue(router.contains("val allCooling = cands.isNotEmpty() && cands.all { health.stateOf(it.key, now) == ModelHealthState.COOLDOWN }"))
        assertTrue(router.contains("RouterReply(ok.text, ok.item, ok.ms, skipped, ok.truncated, rateLimited.toList())"))
        assertTrue(router.contains("if ((f.type == ErrType.RATE_LIMIT || f.type == ErrType.DAILY_LIMIT) && name !in rateLimited) rateLimited += name"))
        assertFalse("오래 기다렸다 같은 모델을 재시도하던 25초 대기 라운드 제거", router.contains("rounds < 4 && wait in 0..25_000"))
        assertFalse("스트림 20초 대기 라운드 제거", router.contains("rounds < 3 && wait in 0..20_000"))
        assertTrue(router.contains("health.orderForTarget(netOrdered, { it.key }, nowMs, latencyTargetMs)"))
        assertTrue("후보를 상태 머신에 등록", router.contains("health.ensure(it.key, ModelHealthRegistry.roleFor(it.providerId, it.modelId), idx)"))
        assertTrue("기존 candidates 시그니처 유지", router.contains("fun candidates(domain: TaskDomain, coding: Boolean = false, localOnly: Boolean = false, intent: IntentKind? = null): List<ChainItem> ="))
        assertTrue("목표 정렬 경로", router.contains("fun candidatesWithLatency("))
        assertTrue("404·인증은 영구 제외", router.contains("health.onFailure(item.key, ErrType.NO_KEY)") || router.contains("health.onFailure("))

        // LlmClients: 429/한도는 어떤 형식 변형으로도 재시도하지 않고 즉시 throw
        val clients = mainSrc("ai/LlmClients.kt")
        assertTrue(clients.contains("fun isImmediateFallback(e: LlmException): Boolean"))
        assertTrue(clients.contains("ErrType.RATE_LIMIT, ErrType.DAILY_LIMIT, ErrType.AUTH, ErrType.NO_KEY -> true"))
        assertTrue("LlmClients 429 즉시 폴백", clients.split("if (isImmediateFallback(e)) throw e").size - 1 >= 3)
        assertFalse(clients.contains("Thread.sleep"))

        // AgentEngine: plan/think/recover/done 호출 전부에 excludeModels + latencyTargetMs, 폴백 로그, 건강 요약
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue("계획 호출 제외", e.contains("excludeModels = app.router.rateLimitedKeys(),"))
        assertTrue("상위 모델 호출 제외 + 목표 정렬", e.contains("latencyTargetMs = smartLatencyTargetMs,"))
        assertTrue("빠른 모델 호출 목표 정렬", e.contains("latencyTargetMs = fastLatencyTargetMs,"))
        assertTrue("재요청 호출 목표 정렬", e.contains("latencyTargetMs = if (useSmartModel) smartLatencyTargetMs else fastLatencyTargetMs,"))
        assertTrue("한도→자동 전환 로그", e.contains("상위 모델 [\${replySmart.rateLimited.first()}] 한도 → [\${ModelSkills.shortName(replySmart.item.modelId)}]로 자동 전환"))
        assertTrue(e.contains("tool = \"모델 폴백\""))
        assertTrue("모델 건강 요약 로그", e.contains("detail = app.router.healthSummary()"))
        assertTrue("계획 후 건강 요약", e.contains("tool = \"모델 건강\""))
        // 상위 모델 한도 시 다른 상위 → 균형 → 빠른 순서로 후보가 이어진다 (orderPremium)
        val planOrder = FastIntentRouter.orderPremium(listOf(groq, flash, claude, pro))
        assertEquals(listOf(pro, claude, flash, groq), planOrder)
    }

    // ─────────── ③ uiControlBalance 슬라이더 실제 동작 ───────────

    @Test
    fun uiControlPolicyBalanceMappingFor1123() {
        // 기본값 0.7 · 범위 0.0..1.0
        assertEquals(0.7f, UiControlPolicy.DEFAULT_BALANCE, 0.0001f)
        assertEquals(0.7f, Settings.UI_CONTROL_BALANCE_DEFAULT, 0.0001f)
        assertEquals(0.7f, Settings.clampUiControlBalance(0.7f), 0.0001f)
        assertEquals(1.0f, Settings.clampUiControlBalance(9f), 0.0001f)
        assertEquals(0.0f, Settings.clampUiControlBalance(-3f), 0.0001f)
        assertEquals(0.7f, Settings.clampUiControlBalance(Float.NaN), 0.0001f)
        assertEquals(1.0f, UiControlPolicy.clamp(Float.POSITIVE_INFINITY), 0.0001f)

        // settleWaitMs: 속도 20ms ↔ 균형 110ms ↔ 정확도 260ms 보간
        assertEquals(20L, UiControlPolicy.settleWaitMs(0f))
        assertEquals(110L, UiControlPolicy.settleWaitMs(0.5f))
        assertEquals(260L, UiControlPolicy.settleWaitMs(1f))
        assertEquals(170L, UiControlPolicy.settleWaitMs(0.7f))
        assertEquals(65L, UiControlPolicy.settleWaitMs(0.25f))
        assertTrue(UiControlPolicy.settleWaitMs(0.2f) < UiControlPolicy.settleWaitMs(0.5f))
        assertTrue(UiControlPolicy.settleWaitMs(0.5f) < UiControlPolicy.settleWaitMs(0.9f))

        // allowBlindBatch: 0.35 미만에서만 허용
        assertTrue(UiControlPolicy.allowBlindBatch(0f))
        assertTrue(UiControlPolicy.allowBlindBatch(0.34f))
        assertFalse(UiControlPolicy.allowBlindBatch(0.35f))
        assertFalse(UiControlPolicy.allowBlindBatch(0.5f))
        assertFalse(UiControlPolicy.allowBlindBatch(0.7f))
        assertTrue(UiControlPolicy.speedFirst(0.3f))
        assertFalse(UiControlPolicy.speedFirst(0.4f))
        // verifyClick: 0.55 이상
        assertFalse(UiControlPolicy.verifyClick(0.5f))
        assertTrue(UiControlPolicy.verifyClick(0.55f))
        assertTrue(UiControlPolicy.verifyClick(0.7f))
        assertTrue(UiControlPolicy.verifyClick(1f))
        // 모델 라우팅 비중
        assertFalse(UiControlPolicy.preferSmartModel(0.59f))
        assertTrue(UiControlPolicy.preferSmartModel(0.6f))
        assertTrue(UiControlPolicy.preferSmartModel(0.7f))
        assertTrue(UiControlPolicy.preferFastModel(0.3f))
        assertTrue(UiControlPolicy.preferFastModel(0.1f))
        assertFalse(UiControlPolicy.preferFastModel(0.31f))
        // OCR 대기 스킵
        assertFalse(UiControlPolicy.ocrWaitEnabled(0.2f))
        assertTrue(UiControlPolicy.ocrWaitEnabled(0.4f))

        // 5단계 라벨
        assertEquals(listOf("속도 최우선", "빠름", "균형", "정확함", "정확도 최우선"), UiControlPolicy.LABELS)
        assertEquals("속도 최우선", UiControlPolicy.labelFor(0f))
        assertEquals("빠름", UiControlPolicy.labelFor(0.3f))
        assertEquals("균형", UiControlPolicy.labelFor(0.5f))
        assertEquals("정확함", UiControlPolicy.labelFor(0.7f))
        assertEquals("정확도 최우선", UiControlPolicy.labelFor(1f))

        // 실행 직전 대상 재확인 (verifyClick)
        val targets = listOf(
            UiControlPolicy.TargetInfo(1, "검색", clickable = true, editable = false),
            UiControlPolicy.TargetInfo(2, "입력창", clickable = true, editable = true),
        )
        assertTrue(UiControlPolicy.clickTargetStillValid(1, "검색", targets))
        assertFalse("번호가 다른 요소로 밀리면 실패", UiControlPolicy.clickTargetStillValid(2, "검색", targets))
        assertFalse("사라진 글자 실패", UiControlPolicy.clickTargetStillValid(null, "삭제", targets))
        assertTrue(UiControlPolicy.clickTargetStillValid(null, "검색", targets))
        // 비전 좌표 탭 재확인
        val boxes = listOf(TapCoordinateResolver.Box(1, 100, 100, 200, 200, clickable = true, editable = false, label = "확인"))
        assertTrue("버튼 위 좌표", UiControlPolicy.tapTargetStillValid(150, 150, 1000, 1000, boxes))
        assertFalse("버튼이 없는 좌표", UiControlPolicy.tapTargetStillValid(900, 900, 1000, 1000, boxes))
        assertTrue("접근성 트리가 비면(캔버스) 보류", UiControlPolicy.tapTargetStillValid(900, 900, 1000, 1000, emptyList()))
        assertTrue(UiControlPolicy.VERIFY_ACTIONS.containsAll(setOf("click", "tap", "type")))
    }

    @Test
    fun uiControlBalanceIsPersistedSyncedAndWiredIntoRealBehaviorFor1123() {
        // Settings 속성 · 기본값 · 스냅샷 동기화
        val settingsSrc = mainSrc("data/Settings.kt")
        assertTrue(settingsSrc.contains("var uiControlBalance: Float"))
        assertTrue(settingsSrc.contains("p.getFloat(\"ui_control_balance\", UI_CONTROL_BALANCE_DEFAULT)"))
        assertTrue(settingsSrc.contains("const val UI_CONTROL_BALANCE_DEFAULT = 0.7f"))
        assertTrue(settingsSrc.contains("e.putFloat(\"ui_control_balance\", clampUiControlBalance(c.uiControlBalance))"))
        assertTrue(settingsSrc.contains("uiControlBalance = uiControlBalance,"))
        val cloud = mainSrc("data/CloudLogic.kt")
        assertTrue(cloud.contains("val uiControlBalance: Float = Settings.UI_CONTROL_BALANCE_DEFAULT"))
        assertTrue(cloud.contains(".put(\"uiControlBalance\", uiControlBalance.toDouble())"))
        assertTrue(cloud.contains("uiControlBalance = Settings.clampUiControlBalance(o.optDouble(\"uiControlBalance\", Settings.UI_CONTROL_BALANCE_DEFAULT.toDouble()).toFloat())"))
        val snap = SettingsSnapshot(uiControlBalance = 0.42f)
        assertTrue(snap.settingsJson().contains("\"uiControlBalance\""))
        assertEquals(0.42f, org.json.JSONObject(snap.settingsJson()).optDouble("uiControlBalance", 0.0).toFloat(), 0.0001f)
        assertEquals(0.42f, SettingsSnapshot.fromSettingsJson(snap.settingsJson())!!.uiControlBalance, 0.0001f)
        assertEquals(1.0f, SettingsSnapshot(uiControlBalance = 7f).sanitized().uiControlBalance, 0.0001f)
        // 이전 스냅샷(필드 없음)은 기본값 0.7
        val old = SettingsSnapshot.fromSettingsJson("{\"agentName\":\"NOX\"}")!!
        assertEquals(0.7f, old.uiControlBalance, 0.0001f)

        // 설정 UI: 슬라이더 · 라벨 · testTag · 이모티콘 0개
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("\"화면 조작: 속도 ↔ 정확도\""))
        assertTrue(hub.contains("UiControlBalanceCard(app.settings, ver)"))
        assertTrue(hub.contains("nox_ui_control_balance_slider"))
        assertTrue(hub.contains("UiControlPolicy.LABELS.forEach"))
        assertTrue(hub.contains("onValueChangeFinished = { settings.uiControlBalance = UiControlPolicy.clamp(draft) }"))
        assertTrue(hub.contains("UiControlPolicy.settleWaitMs(b)"))
        val block = hub.substringAfter("private fun UiControlBalanceCard(").substringBefore("private fun ThemeModeCard(")
        val emoji = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]|[☀-➿]")
        assertFalse("새 슬라이더 UI 이모티콘 0개", emoji.containsMatchIn(block))

        // 실제 동작 연동 — 모델 라우팅 비중 (FastIntentRouter.orderDeviceByBalance)
        val pro = item("gemini", "gemini-2.5-pro", true)
        val claude = item("anthropic", "claude-sonnet-5-5", true)
        val flash = item("gemini", "gemini-2.5-flash", true)
        val groq = item("groq", "openai/gpt-oss-120b")
        val items = listOf(groq, flash, claude, pro)
        assertEquals("0.7(정확함) → 상위 정확 모델 최우선", pro, FastIntentRouter.orderDeviceByBalance(items, 0.7f).first())
        assertEquals("0.9(정확도 최우선) → 상위 정확 모델 최우선", pro, FastIntentRouter.orderDeviceByBalance(items, 0.9f).first())
        val fastFirst = FastIntentRouter.orderDeviceByBalance(items, 0.2f)
        assertFalse("0.2(속도 우선) → 상위 모델 고정 아님", fastFirst.first() == pro)
        assertEquals(FastIntentRouter.orderDevice(items), fastFirst)
        val router = mainSrc("ai/ModelRouter.kt")
        assertTrue(router.contains("FastIntentRouter.orderDeviceByBalance(tuned, s.uiControlBalance, ewmaMs, slowUntil, nowMs)"))
        assertTrue(router.contains("UiControlPolicy.preferSmartModel(s.uiControlBalance)"))
        assertTrue("기존 orderDevice 호출도 유지", router.contains("FastIntentRouter.orderDevice(noWeak, ewmaMs, slowUntil, nowMs)"))

        // AgentEngine 실제 배선
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val uiBalance = UiControlPolicy.clamp(app.settings.uiControlBalance)"))
        assertTrue(e.contains("val uiSettleWaitMs = UiControlPolicy.settleWaitMs(uiBalance)"))
        assertTrue(e.contains("val allowBlindBatch = UiControlPolicy.allowBlindBatch(uiBalance)"))
        assertTrue(e.contains("val verifyClickTargets = UiControlPolicy.verifyClick(uiBalance)"))
        assertTrue("클릭 후 대기 슬라이더 반영", e.contains("isTapAction -> uiSettleWaitMs"))
        assertTrue("속도 우선에서만 다중 동작 배치", e.contains("if (allowBlindBatch) Prompt.parseBatch(replyText) else single"))
        assertTrue("속도 우선에서만 여러 단계 계획", e.contains("if (allowBlindBatch) Prompt.parsePlan(replyText) else single"))
        assertTrue("0.35 이상은 클릭 1회 뒤 새 화면 확인", e.contains("if (!allowBlindBatch) break"))
        assertTrue("실행 직전 대상 재확인 호출", e.contains("verifyTargetFresh(action, freshSnap, svc)"))
        assertTrue(e.contains("private suspend fun verifyTargetFresh("))
        assertTrue("0.35 미만 단순 스텝 상위 모델 승격 억제", e.contains(") && !(UiControlPolicy.speedFirst(uiBalance) && !checklist.allDone())"))
        assertTrue("상위 모델 목표 1000ms 정렬", e.contains("val smartLatencyTargetMs: Long? = if (uiBalance < UiControlPolicy.SMART_MODEL_FROM) ModelHealthRegistry.LATENCY_TARGET_MS else null"))
    }

    // ─────────── ④ 화면 조작 중 오버레이 — 모서리 유리 굴절만 ───────────

    @Test
    fun cornerOnlyGlassOverlayWithoutTopFacePillFor1123() {
        val o = mainSrc("agent/Overlay.kt")
        // 위 가운데 표정 알약(얼굴·이름·상태·× 중지) 완전 삭제
        assertFalse(o.contains("EmoBadgeView"))
        assertFalse(o.contains("EmoRobotRenderer"))
        assertFalse(o.contains("ensureBadge"))
        assertFalse(o.contains("badgeWin"))
        assertFalse(o.contains("Gravity.TOP or Gravity.CENTER_HORIZONTAL"))
        assertFalse(o.contains("EmoFaceState"))
        // 측면 장벽이던 전체 엣지 글로우 삭제
        assertFalse(o.contains("EdgeGlowView"))
        assertFalse(o.contains("edgeWin"))

        // 1.0.125 — 네 모서리 TaskCornerGlass 완전 삭제 · 하단 중앙 황금비율 유리 구슬 알약 TaskStatusGlassPill 로 교체
        assertFalse("1.0.125 — TaskCornerGlass 제거", o.contains("object TaskCornerGlass"))
        assertFalse("1.0.125 — CornerGlassView 제거", o.contains("CornerGlassView"))
        assertFalse(o.contains("ensureCorners"))
        assertFalse(o.contains("cornerWins"))
        assertTrue(o.contains("object TaskStatusGlassPill"))
        assertTrue(o.contains("const val GOLDEN_RATIO = 1.618f"))
        assertTrue(o.contains("const val SUBTLE_BLUR_RADIUS_DP = 5f"))
        assertTrue(o.contains("const val FIXED_WIDTH_DP = 280"))
        assertTrue(o.contains("const val HEIGHT_DP = 64"))
        assertTrue(o.contains("const val MIN_WIDTH_DP = 104"))
        assertTrue(o.contains("const val BOTTOM_MARGIN_DP = 24"))
        assertTrue(o.contains("val WINDOW_FLAGS: Int = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN"))
        assertTrue(o.contains("TYPE_ACCESSIBILITY_OVERLAY"))
        assertTrue(o.contains("alwaysNotTouchable = false"))
        // 무채색 유리 굴절 — 이중 프레넬 림 + 스펙큘러 하이라이트 + 내측 반사선, 블러·과한 빛 번짐 없음
        assertTrue(o.contains("private class TaskStatusPillView("))
        assertTrue(o.contains("Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL"))
        assertTrue(o.contains("path.addRoundRect(rect, radius, radius, Path.Direction.CW)"))
        assertTrue(o.contains("canvas.clipPath(clipPath)"))
        assertTrue(o.contains("canvas.drawPath(path, rimPaint)"))
        assertTrue(o.contains("canvas.drawPath(innerPath, innerRimPaint)"))
        assertTrue(o.contains("specularPaint"))
        assertTrue(o.contains("diagonalPaint"))
        assertTrue(o.contains("bottomRimPaint"))
        assertTrue(o.contains("stopGlyphPaint"))
        assertTrue(o.contains("val RIM_COLOR: Int = 0xFFFFFFFF.toInt()"))
        assertFalse("블러 없음", o.contains("BlurMaskFilter"))
        assertFalse("그림자 블러 없음", o.contains("setShadowLayer"))
        assertFalse("파랑·보라 색조 없음", o.contains("#8C9EFF") || o.contains("#9FB0CF"))
        // 기존 완료 배지 제거 불변식 유지
        assertTrue(o.contains("val showResult = false"))
        assertFalse(o.contains("\${agentNameNow()} 완료"))
        // render() 는 실행 중 알약만 부착
        val render = o.substring(o.indexOf("fun render(s: AgentState)"), o.indexOf("private fun openApp()"))
        assertTrue(render.contains("ensurePill()"))
        assertTrue(render.contains("pillWin?.let { attach(it) }"))
        assertTrue(render.contains("detach(pillWin)"))
        assertFalse(render.contains("badge"))
    }

    // ─────────── ⑤ 6초 지연 — 구간별 계측 · 비블로킹 OCR · 429 즉시 폴백 ───────────

    @Test
    fun stepLatencyLogsStagesAndSlowTagOver1000msFor1123() {
        // 정확한 한 줄 형식
        val line = StepLatency.format(12L, 0L, "gemini-flash-latest", 820L, 145L, 977L)
        assertEquals("캡처 12ms · OCR 0ms · 모델(gemini-flash-latest) 820ms · 실행 145ms · 합계 977ms (목표 1000ms)", line)
        assertFalse(line.contains(StepLatency.SLOW_TAG))

        // 1000ms 목표를 넘긴 구간에만 [느림] 태그
        val slow = StepLatency.format(15L, 950L, "gemini-pro-latest", 6_000L, 145L, 7_110L)
        assertTrue(slow.contains("OCR 950ms ·"))
        assertTrue("모델 6초 → [느림]", slow.contains("모델(gemini-pro-latest) 6000ms[느림]"))
        assertTrue("합계 7.1초 → [느림]", slow.contains("합계 7110ms[느림]"))
        assertFalse("캡처 15ms 는 느림 아님", slow.contains("캡처 15ms[느림]"))
        assertTrue(slow.endsWith("(목표 1000ms)"))
        assertEquals("[느림]", StepLatency.tag(1001L))
        assertEquals("", StepLatency.tag(1000L))
        assertEquals(1000L, StepLatency.TARGET_MS)

        // 결측·음수는 0ms 로 안전 처리, 빈 모델명은 '없음'
        assertEquals("캡처 0ms · OCR 0ms · 모델(없음) 0ms · 실행 0ms · 합계 0ms (목표 1000ms)", StepLatency.format(-5L, -1L, "  ", -3L, -9L, -2L))

        // AgentEngine: 매 화면 조작 스텝마다 기록
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("tool = \"스텝 지연\""))
        assertTrue(e.contains("StepLatency.format(captureMs, ScreenOcrAssist.lastReadMs, modelLabel, modelMsForLog, execMs, stepTotalMs)"))
        assertTrue(e.contains("val stepStartMs = SystemClock.uptimeMillis()"))
        assertTrue(e.contains("captureMs += SystemClock.uptimeMillis() - snapReadStart"))
        assertTrue(e.contains("val execMs = System.currentTimeMillis() - toolStartMs"))
        assertTrue("캡처(스크린샷) 시간도 캡처 구간에 합산", e.contains("captureMs += SystemClock.uptimeMillis() - shotT0"))
    }

    @Test
    fun ocrAssistNeverBlocksActionLoopFor1123() {
        // 인터페이스: cachedNow() 는 기다림 없이 즉시 반환(기본 null)
        val ocr = mainSrc("agent/ScreenOcrAssist.kt")
        assertTrue(ocr.contains("fun cachedNow(): List<OcrLine>? = null"))
        assertTrue(ocr.contains("val fast = e.cachedNow()"))
        assertTrue(ocr.contains("if (fast != null) {"))
        assertTrue(ocr.contains("fun lines(nowMs: Long = SystemClock.uptimeMillis(), blockOnMiss: Boolean = true): List<OcrLine>"))
        assertTrue(ocr.contains("if (!blockOnMiss) {"))
        assertTrue(ocr.contains("var lastReadMs: Long = 0L"))
        assertTrue(ocr.contains("var lastOcrWorkMs: Long = 0L"))
        assertTrue(ocr.contains("fun reportWork(ms: Long)"))

        val engine = mainSrc("agent/MlKitScreenOcrEngine.kt")
        assertTrue(engine.contains("override fun cachedNow(): List<OcrLine>? = cached"))
        assertTrue(engine.contains("ScreenOcrAssist.reportWork(ms)"))
        assertTrue(engine.contains("var lastRecognizeMs: Long = 0L"))
        assertTrue("기존 900ms 타임아웃 상수 유지(백그라운드 계산에만 적용)", engine.contains("const val OCR_TIMEOUT_MS = 900L"))

        // ScreenModel: 캐시 즉시 반환 + 속도 우선 모드(<0.35)에서는 OCR 병합 스킵
        val model = mainSrc("agent/ScreenModel.kt")
        assertTrue(model.contains("val ocrBalance = runCatching { com.nexus.agent.NexusApp.instance.settings.uiControlBalance }"))
        assertTrue(model.contains("if (UiControlPolicy.ocrWaitEnabled(ocrBalance)) runCatching { ScreenOcrAssist.lines() }.getOrDefault(emptyList()) else emptyList()"))
        assertTrue(model.contains("take(ScreenChangeStore.MAX_SUMMARY_CHARS + 80)"))

        // ScreenCaptureStream: OCR 은 별도 스레드, 캡처 스레드는 프레임 계속 수신
        val stream = mainSrc("agent/ScreenCaptureStream.kt")
        assertTrue(stream.contains("Executors.newSingleThreadExecutor { r -> Thread(r, \"nox-screen-ocr\").apply { isDaemon = true } }"))
        assertTrue(stream.contains("if (!ocrBusy.compareAndSet(false, true))"))
        assertTrue(stream.contains("ocrBusy.set(false)"))
        assertTrue(stream.contains("runCatching { ocrWorker?.shutdownNow() }"))
    }

    @Test
    fun promptStaysCompactAndSummaryLogsHealthFor1123() {
        // ScreenChangeStore 요약 상한 · 중복 OCR 제거
        val store = mainSrc("agent/ScreenChangeStore.kt")
        assertTrue(store.contains("const val MAX_SUMMARY_CHARS = 600"))
        assertTrue(store.contains("val seenOcr = HashSet<String>()"))
        assertTrue(store.contains("val changedFrames = ring.filter { it.changed }"))
        assertTrue(store.contains("fun recordFrame("))
        assertTrue(store.contains("val changed: Boolean = true"))
        assertFalse(store.contains("import android."))

        // DiagnosticLog 에 모델 건강 요약이 남는다
        val reg = ModelHealthRegistry { 1_000L }
        reg.ensure("a/1", ModelRole.SMART, 0)
        reg.ensure("b/2", ModelRole.FAST, 1)
        reg.ensure("c/3", ModelRole.BALANCED, 2)
        reg.onRateLimit("b/2", retryAfterSec = 30L)
        reg.onFailure("c/3", ErrType.NOT_FOUND)
        assertEquals("모델 건강: 가능 1 / 대기 1 / 제외 1", reg.summary(1_000L))
        DiagnosticLog.record(DiagnosticLog.Kind.INFO, tool = "모델 건강", ok = true, detail = reg.summary(1_000L))
        assertTrue(DiagnosticLog.formatAll().contains("모델 건강: 가능 1 / 대기 1 / 제외 1"))
    }

    // ─────────── ⑥ 버전 · README · 이전 불변식 ───────────

    @Test
    fun versionBumpedTo1123AndReadmeAndInvariantsFor1123() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=127"))
        assertTrue(props.contains("versionName=1.0.127"))
        assertEquals("1.0.127", BuildConfig.VERSION_NAME)
        assertEquals(127, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.123"))
        assertTrue("1.0.123 이 1.0.122 위에 있다", readme.indexOf("## NOX 1.0.123") in 0 until readme.indexOf("## NOX 1.0.122"))
        assertTrue(readme.contains("Version1123Test.kt"))
        listOf(
            "ModelHealthRegistry", "UiControlPolicy", "uiControlBalance", "TaskCornerGlass", "recordUnchangedFrames",
            "StepLatency", "[느림]", "모델 건강", "LATENCY_TARGET_MS", "FAST_GUARD_TIMEOUT_MS", "수신 N프레임",
            "전체 기록", "변화만 보기", "cachedNow", "최대 15초",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1123Test.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/ai/ModelHealthRegistry.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/UiControlPolicy.kt").isFile)

        // 런처 아이콘 불변 (1.0.107 이후 동일)
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
        )
        for ((rel, hash) in expected) assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))

        // 1.0.122 이하 핵심 불변식 유지
        assertEquals(Int.MAX_VALUE, com.nexus.agent.agent.ToolLoopGuard.UNLIMITED_STEPS)
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("const val TAP_DURATION_MS = 20L"))
        assertTrue(mainSrc("ui/LiquidGlass.kt").contains("fun Modifier.noxGlassSurface("))
        assertTrue(mainSrc("agent/ToolLoopGuard.kt").contains("val UI_ACTION_TOOLS: Set<String>"))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val MAX_FRAMES = 120"))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val CHANGE_THRESHOLD = 2.0"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("Screen.DIAGNOSTICS -> DiagnosticLogScreen(activity, go)"))
        assertTrue(mainSrc("agent/ScreenModel.kt").contains("ScreenOcrAssist.lines()"))
        assertTrue(mainSrc("ai/ModelRouter.kt").contains("ModelRoutePlanner.forNetwork(quickFirst, online, localItem, baseUrlOf, explicitLocalOnly = localOnly)"))
    }
}
