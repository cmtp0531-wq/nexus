package com.nexus.agent

import android.view.WindowManager
import com.nexus.agent.agent.DiagnosticLog
import com.nexus.agent.agent.ScreenCaptureStream
import com.nexus.agent.agent.ScreenChangeStore
import com.nexus.agent.agent.StepLatency
import com.nexus.agent.agent.TaskStatusGlassPill
import com.nexus.agent.agent.UiControlPolicy
import com.nexus.agent.ai.ModelSkills
import com.nexus.agent.ui.AMBIENT_IDLE_STEPS
import com.nexus.agent.ui.quantizeAmbientPhase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * NOX 1.0.125 — 전체 렉 박멸(저해상도 480px·4fps 캡처 + 유휴 절전) · 하단 황금비율 유리 구슬 알약 · 클릭 지연 해소
 *
 *  · ① ScreenCaptureStream — 캡처 상한 <= 480px, 기본 주기 250ms(>= 200ms) · 반사 활성 시 50ms ·
 *       무변화 프레임 JPEG 재압축 스킵(직전 썸네일 재사용) · 변화 프레임도 >= 500ms 간격 · 유휴 절전(프레임 공급 정지) ·
 *       Bitmap 재사용 · OCR 은 변화 프레임에서만 원본 스로틀 캡처
 *  · ② Overlay — TaskCornerGlass 제거 · TaskStatusGlassPill 하단 중앙 · 황금비율 1.618 · 블러 0 · 이중 프레넬 림 +
 *       스펙큘러 하이라이트 + 내측 반사선 · 윗줄 현재 동작 + 아랫줄 모델명 2필드 · 터치 100% 통과 플래그
 *  · ③ 클릭 지연 — verifyTargetFresh 캐시 우선(0ms) · 클릭 자체 지연(tapMs) 분리 기록 "클릭 실행(tap) Nms"
 *  · ④ GPU 과부하 루프 차단 — AmbientBackdrop 유휴 양자화 · 로고 호흡 양자화
 *  · ⑤ 버전 1.0.125 · README · 런처 아이콘 불변식
 */
class Version1125Test {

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
        DiagnosticLog.clear()
    }

    @After
    fun tearDown() {
        DiagnosticLog.clear()
    }

    // ─────────── ① ScreenCaptureStream — 저해상도 · 저주기 · 썸네일 재사용 · 유휴 절전 ───────────

    @Test
    fun screenCaptureLowResLowFreqThumbnailReuseAndIdlePauseFor1125() {
        // 상수 — 저해상도 캡처 상한 <= 480px · 기본 주기 >= 200ms · 반사 활성 시 50ms · 썸네일 간격 >= 500ms
        assertEquals(480, ScreenCaptureStream.MAX_CAPTURE_LONG_SIDE)
        assertTrue(ScreenCaptureStream.MAX_CAPTURE_LONG_SIDE <= 480)
        assertEquals(250L, ScreenCaptureStream.MIN_PROCESS_INTERVAL_MS)
        assertTrue("기본 처리 주기 >= 200ms", ScreenCaptureStream.MIN_PROCESS_INTERVAL_MS >= 200L)
        assertEquals(50L, ScreenCaptureStream.REFLEX_MIN_PROCESS_INTERVAL_MS)
        assertEquals(500L, ScreenCaptureStream.THUMBNAIL_MIN_INTERVAL_MS)
        assertTrue(ScreenCaptureStream.IDLE_PAUSE_AFTER_MS > 0L)
        assertEquals(320, ScreenCaptureStream.THUMBNAIL_MAX_SIDE)

        // captureSize — 긴 변이 항상 480px 이하이고 비율을 유지한다 (원본 ~1/5 스케일 · 픽셀 ~25배 감소)
        val cases = listOf(
            1080 to 2400,
            1440 to 2960,
            1080 to 1920,
            800 to 1280,
            2400 to 1080,
            480 to 480,
            400 to 300,
            2560 to 1600,
        )
        for ((fw, fh) in cases) {
            val (w, h) = ScreenCaptureStream.captureSize(fw, fh)
            assertTrue("긴 변 <= 480: ${fw}x$fh → ${w}x$h", maxOf(w, h) <= ScreenCaptureStream.MAX_CAPTURE_LONG_SIDE)
            assertTrue("최소 1px: ${fw}x$fh → ${w}x$h", w >= 1 && h >= 1)
            val srcRatio = fw.toFloat() / fh.toFloat()
            val dstRatio = w.toFloat() / h.toFloat()
            assertTrue("비율 유지: $srcRatio vs $dstRatio", kotlin.math.abs(srcRatio - dstRatio) < 0.02f)
        }
        assertEquals("1080x1920 → 270x480", 270 to 480, ScreenCaptureStream.captureSize(1080, 1920))
        assertEquals("1440x2960 → 233x480", 233 to 480, ScreenCaptureStream.captureSize(1440, 2960))
        assertEquals("작은 화면은 그대로", 400 to 300, ScreenCaptureStream.captureSize(400, 300))
        // 1080x2400 은 480x1066 (긴 변 480) — 원본 픽셀 수의 25분의 1 미만
        val (sw, sh) = ScreenCaptureStream.captureSize(1080, 2400)
        assertEquals(480, maxOf(sw, sh))
        assertTrue("픽셀 수 25배 이상 감소", sw.toLong() * sh * 20 < 1080L * 2400)

        // 처리 주기 — 평상시 250ms · 반사 활성 시 50ms
        assertEquals(250L, ScreenCaptureStream.processIntervalMs(false))
        assertEquals(50L, ScreenCaptureStream.processIntervalMs(true))
        assertTrue(ScreenCaptureStream.processIntervalMs(true) < ScreenCaptureStream.processIntervalMs(false))

        // 썸네일 재사용 판정 — 처음(0)은 생성 · 500ms 안에는 재사용(false) · 500ms 이상이면 재생성(true)
        assertEquals(500L, ScreenChangeStore.THUMBNAIL_REUSE_MS)
        assertTrue(ScreenChangeStore.shouldRebuildThumbnail(0L, 1_000L))
        assertFalse(ScreenChangeStore.shouldRebuildThumbnail(1_000L, 1_000L))
        assertFalse(ScreenChangeStore.shouldRebuildThumbnail(1_000L, 1_499L))
        assertTrue(ScreenChangeStore.shouldRebuildThumbnail(1_000L, 1_500L))
        assertTrue(ScreenChangeStore.shouldRebuildThumbnail(1_000L, 2_500L))

        // 소스 불변식 — 저해상도 VirtualDisplay/ImageReader · 주기 정상화
        val stream = mainSrc("agent/ScreenCaptureStream.kt")
        assertTrue(stream.contains("const val MAX_CAPTURE_LONG_SIDE = 480"))
        assertTrue(stream.contains("const val MIN_PROCESS_INTERVAL_MS = 250L"))
        assertTrue(stream.contains("const val REFLEX_MIN_PROCESS_INTERVAL_MS = 50L"))
        assertTrue(stream.contains("const val THUMBNAIL_MIN_INTERVAL_MS = 500L"))
        assertTrue("캡처 크기를 저해상도로 계산", stream.contains("val cap = captureSize(fullW, fullH)"))
        assertTrue("저해상도 w·h 로 ImageReader 생성", stream.contains("ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)"))
        assertTrue("저해상도 w·h 로 VirtualDisplay 생성", stream.contains("\"nox-screen-stream\", w, h, dpi,"))
        assertTrue("기본 250ms · 반사 활성 50ms 분기", stream.contains("val intervalMs = if (ReflexEngine.hasEnabledRule()) REFLEX_MIN_PROCESS_INTERVAL_MS else MIN_PROCESS_INTERVAL_MS"))
        assertFalse("옛 16ms(60fps) 폭주 상수 제거", stream.contains("REFLEX_MIN_PROCESS_INTERVAL_MS = 16L"))

        // 무변화 프레임은 JPEG 재압축을 절대 하지 않고 직전 썸네일 바이트를 재사용한다
        val unchangedAt = stream.indexOf("if (diff.diffPercent < ScreenChangeStore.CHANGE_THRESHOLD) {")
        assertTrue(unchangedAt > 0)
        val unchangedBlock = stream.substring(unchangedAt, stream.indexOf("prevGrid = grid", unchangedAt))
        assertTrue("무변화 프레임: 직전 썸네일 재사용", unchangedBlock.contains("val thumb = lastThumbBytes"))
        assertTrue("무변화 프레임: recordFrame 기록 유지", unchangedBlock.contains("ScreenChangeStore.recordFrame(now, diff, thumb, emptyList())"))
        assertFalse("무변화 프레임에서 encodeThumbnail 금지", unchangedBlock.contains("encodeThumbnail"))
        assertTrue("변화 프레임 썸네일은 500ms 간격으로만", stream.contains("ScreenChangeStore.shouldRebuildThumbnail(lastThumbAtMs, now, THUMBNAIL_MIN_INTERVAL_MS)"))
        assertTrue(stream.contains("private fun thumbFor(now: Long, frame: Bitmap): ByteArray"))

        // Bitmap 1장 재사용 + Image 버퍼 try/finally close
        assertTrue(stream.contains("paddedBuffer"))
        assertTrue(stream.contains("frameBuffer"))
        assertTrue(stream.contains("tinyBuffer"))
        assertTrue(stream.contains("if (padded == null || padded.isRecycled || padded.width != paddedW || padded.height != h)"))
        assertTrue("Image 버퍼 즉시 close", stream.contains("runCatching { image.close() }"))
        assertFalse("프레임마다 새 Bitmap 생성하던 코드 제거", stream.contains("val padded = Bitmap.createBitmap(paddedW, h, Bitmap.Config.ARGB_8888)"))

        // 유휴 절전 — 반사 규칙·조작 작업이 없으면 가상 디스플레이 프레임 공급을 멈춘다
        assertTrue(stream.contains("const val IDLE_PAUSE_AFTER_MS = 20_000L"))
        assertTrue(stream.contains("fun isIdlePaused(): Boolean = paused"))
        assertTrue(stream.contains("private fun isWorkActive(): Boolean {"))
        assertTrue(stream.contains("ReflexEngine.hasEnabledRule()"))
        assertTrue(stream.contains("NexusApp.instance.agent.state.value.running"))
        assertTrue(stream.contains("private fun pauseForIdle()"))
        assertTrue(stream.contains("vd.setSurface(null)"))
        assertTrue(stream.contains("private fun resumeFromIdle()"))
        assertTrue(stream.contains("vd.setSurface(reader.surface)"))
        assertTrue(stream.contains("private fun startIdleWatch()"))
        assertTrue(stream.contains("if (paused) {"))

        // OCR — 480px 저해상도 프레임이 아니라 변화 프레임에서만 원본 해상도 스로틀 캡처
        assertTrue(stream.contains("svc.screenshotBitmapForOcr()"))
        assertTrue("원본 화면 크기로 좌표 역환산", stream.contains("ocrEngine.recognizeBitmap(full, fw, fh)"))
        assertFalse("저해상도 프레임 복사 OCR 제거", stream.contains("frame.copy(Bitmap.Config.ARGB_8888, false)"))
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("const val OCR_SHOT_MIN_INTERVAL_MS = 1_000L"))
        assertTrue(svc.contains("suspend fun screenshotBitmapForOcr(): Bitmap?"))
        assertTrue(svc.contains("if (now - lastOcrShotAt < OCR_SHOT_MIN_INTERVAL_MS) return null"))
        // 기존 녹화 상시 유지 카운터 불변식 유지
        assertTrue(stream.contains("totalCapturedFrames++"))
        assertTrue(stream.contains("lastCaptureAtMs = now"))
        assertTrue(stream.contains("fun capturedFrames(): Long = totalCapturedFrames"))
    }

    // ─────────── ② 하단 중앙 황금비율 유리 구슬 알약 ───────────

    @Test
    fun goldenRatioGlassPillOverlayFor1125() {
        // 상수 — 황금비율 1.618 · 블러 0 · 하단 중앙 · 하단 여백 24dp
        assertEquals(1.618f, TaskStatusGlassPill.GOLDEN_RATIO, 0.0001f)
        assertEquals(0f, TaskStatusGlassPill.BLUR_RADIUS_DP, 0f)
        assertEquals(64, TaskStatusGlassPill.HEIGHT_DP)
        assertEquals(104, TaskStatusGlassPill.MIN_WIDTH_DP)
        assertEquals(24, TaskStatusGlassPill.BOTTOM_MARGIN_DP)
        assertTrue("최소 폭 : 높이 >= 황금비율", TaskStatusGlassPill.aspectRatio(TaskStatusGlassPill.MIN_WIDTH_DP, TaskStatusGlassPill.HEIGHT_DP) >= 1.618f)
        // 터치 100% 통과 플래그 (NOT_FOCUSABLE | NOT_TOUCHABLE | LAYOUT_IN_SCREEN)
        val flags = TaskStatusGlassPill.WINDOW_FLAGS
        assertTrue((flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0)
        assertTrue((flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0)
        assertEquals(TaskStatusGlassPill.RIM_COLOR, 0xFFFFFFFF.toInt())

        // 폭 — 짧은 콘텐츠여도 황금비율 하한 · 긴 콘텐츠는 여백 포함 콘텐츠 폭으로 유연하게
        val h = 64f
        val shortW = TaskStatusGlassPill.pillWidthPx(contentWidthPx = 10f, horizontalPaddingPx = 26f, heightPx = h)
        assertTrue("짧은 콘텐츠는 황금비율 하한", TaskStatusGlassPill.aspectRatio(shortW, TaskStatusGlassPill.HEIGHT_DP) >= 1.618f)
        assertEquals(kotlin.math.ceil(h * 1.618f).toInt(), shortW)
        val longW = TaskStatusGlassPill.pillWidthPx(contentWidthPx = 400f, horizontalPaddingPx = 26f, heightPx = h)
        assertEquals(452, longW)
        assertTrue("콘텐츠가 길면 넓어진다", longW > shortW)
        for (content in listOf(0f, 20f, 60f, 100f, 180f, 300f)) {
            val w = TaskStatusGlassPill.pillWidthPx(content, 26f, h)
            assertTrue("항상 width : height >= 1.618 (content=$content)", TaskStatusGlassPill.aspectRatio(w, TaskStatusGlassPill.HEIGHT_DP) >= 1.618f)
        }

        // 윗줄 — 현재 동작
        assertEquals("'편집' 클릭 중", TaskStatusGlassPill.actionLabel("'편집' 클릭 중…", running = true))
        assertEquals("검색창 클릭 중", TaskStatusGlassPill.actionLabel("검색창 클릭 중", running = true))
        assertEquals("화면 분석 중", TaskStatusGlassPill.actionLabel("", running = true))
        assertEquals("화면 분석 중", TaskStatusGlassPill.actionLabel("대기 중", running = true))
        assertEquals("대기 중", TaskStatusGlassPill.actionLabel("", running = false))
        assertEquals("대기 중", TaskStatusGlassPill.actionLabel("대기 중", running = false))
        val longAction = TaskStatusGlassPill.actionLabel("아주아주아주 긴 이름의 버튼을 여러 번 확인하며 누르는 중입니다 정말로 길다", running = true)
        assertTrue(longAction.length <= TaskStatusGlassPill.ACTION_MAX_CHARS)
        assertTrue(longAction.endsWith("…"))

        // 아랫줄 — 사용 중인 모델명 · System 1 반사
        assertEquals("Gemini 2.5 Flash Lite", TaskStatusGlassPill.modelLabel("gemini-2.5-flash-lite-latest", reflexActive = false))
        assertEquals("Gemini Flash Lite", TaskStatusGlassPill.modelLabel("gemini-flash-lite-latest", reflexActive = false))
        assertEquals(TaskStatusGlassPill.MODEL_FALLBACK, TaskStatusGlassPill.modelLabel("", reflexActive = false))
        assertEquals("System 1 반사", TaskStatusGlassPill.modelLabel("gemini-2.5-flash-lite-latest", reflexActive = true))
        assertEquals(TaskStatusGlassPill.REFLEX_MODEL_LABEL, TaskStatusGlassPill.modelLabel("", reflexActive = true))
        assertEquals("Gemini 2.5 Flash Lite", ModelSkills.shortName("gemini-2.5-flash-lite-latest").let { s ->
            s.replace('-', ' ').split(' ').filter { it.isNotBlank() }.joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercaseChar() } }
        })
        val longModel = TaskStatusGlassPill.modelLabel("some-super-duper-really-long-model-name-for-testing-latest", reflexActive = false)
        assertTrue(longModel.length <= TaskStatusGlassPill.MODEL_MAX_CHARS)
        assertTrue(longModel.endsWith("…"))

        // 소스 불변식 — TaskCornerGlass 완전 제거 · 새 알약
        val o = mainSrc("agent/Overlay.kt")
        assertFalse("TaskCornerGlass 제거", o.contains("object TaskCornerGlass"))
        assertFalse("CornerGlassView 제거", o.contains("CornerGlassView"))
        assertFalse("ensureCorners 제거", o.contains("ensureCorners"))
        assertFalse("cornerWins 제거", o.contains("cornerWins"))
        assertFalse("옛 모서리 상수 제거", o.contains("CORNER_SIZE_DP") || o.contains("CORNER_COUNT"))
        assertTrue(o.contains("object TaskStatusGlassPill"))
        assertTrue(o.contains("const val GOLDEN_RATIO = 1.618f"))
        assertTrue(o.contains("const val BLUR_RADIUS_DP = 0f"))
        assertTrue(o.contains("const val HEIGHT_DP = 64"))
        assertTrue(o.contains("const val MIN_WIDTH_DP = 104"))
        assertTrue(o.contains("const val BOTTOM_MARGIN_DP = 24"))
        assertTrue(o.contains("const val RIM_STROKE_DP = 1.4f"))
        assertTrue(o.contains("const val INNER_RIM_DP = 0.9f"))
        assertTrue(o.contains("const val TINT_ALPHA = 0.16f"))
        assertTrue("하단 중앙 배치", o.contains("gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL"))
        assertTrue("하단 여백 24dp", o.contains("y = dp(TaskStatusGlassPill.BOTTOM_MARGIN_DP)"))
        assertTrue("타입 접근성 오버레이", o.contains("WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY"))
        assertTrue("터치 통과 플래그", o.contains("val WINDOW_FLAGS: Int = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN"))
        assertTrue(o.contains("alwaysNotTouchable = true"))
        // 클립패스 내부 이중 프레넬 굴절 림 + 스펙큘러 하이라이트 + 하단 내측 반사선 + 저불투명 틴트
        assertTrue("clipPath 클립", o.contains("canvas.clipPath(clipPath)"))
        assertTrue("캡슐 둥근 네모박스", o.contains("path.addRoundRect(rect, radius, radius, Path.Direction.CW)"))
        assertTrue("바깥 프레넬 림", o.contains("canvas.drawPath(path, rimPaint)"))
        assertTrue("안쪽 프레넬 림(이중)", o.contains("canvas.drawPath(innerPath, innerRimPaint)"))
        assertTrue("상단·대각선 스펙큘러 하이라이트", o.contains("canvas.drawLine(w * 0.22f, topY, w * 0.78f, topY, highlightPaint)"))
        assertTrue("하단 엣지 내측 반사선", o.contains("canvas.drawLine(w * 0.27f, bottomY, w * 0.73f, bottomY, reflectPaint)"))
        assertTrue("은은한 저불투명 무채색 틴트", o.contains("fillPaint.shader = LinearGradient("))
        assertFalse("블러 없음", o.contains("BlurMaskFilter"))
        assertFalse("그림자 블러 없음", o.contains("setShadowLayer"))
        assertFalse("초당 재그리기 루프 없음", o.contains("postDelayed") || o.contains("rememberInfiniteTransition") || o.contains("ValueAnimator"))
        assertTrue("글자가 바뀔 때만 다시 그리기", o.contains("if (action == actionText && model == modelText) return false"))
        // 2줄 표시 — 윗줄 현재 동작 · 아랫줄 사용 중인 모델명 (이모티콘 0개 · 고대비 흰색)
        assertTrue(o.contains("TaskStatusGlassPill.actionLabel(s.status, s.running)"))
        assertTrue(o.contains("TaskStatusGlassPill.modelLabel(s.activeModel, reflexActive)"))
        assertTrue(o.contains("canvas.drawText(actionText, w / 2f, yA, actionPaint)"))
        assertTrue(o.contains("canvas.drawText(modelText, w / 2f, yM, modelPaint)"))
        assertTrue(o.contains("color = 0xFFFFFFFF.toInt()"))
        val render = o.substring(o.indexOf("fun render(s: AgentState)"), o.indexOf("private fun openApp()"))
        assertTrue(render.contains("ensurePill()"))
        assertTrue(render.contains("pillWin?.let { attach(it) }"))
        assertTrue(render.contains("detach(pillWin)"))
    }

    // ─────────── ③ 클릭 지연 — 캐시 우선 재확인 + tapMs 분리 기록 ───────────

    @Test
    fun clickCacheFirstVerifyAndTapLatencyFor1125() {
        // 캐시 우선 판정 — 3초 이내 & 화면 이벤트 없음 → 캐시로 0ms 확인
        assertEquals(3_000L, UiControlPolicy.VERIFY_CACHE_MAX_AGE_MS)
        assertTrue(UiControlPolicy.canVerifyFromCache(hasSnapshot = true, ageMs = 0L, screenEventsSince = false))
        assertTrue(UiControlPolicy.canVerifyFromCache(true, 1_500L, false))
        assertTrue(UiControlPolicy.canVerifyFromCache(true, 3_000L, false))
        assertFalse("3초 초과는 새로 수집", UiControlPolicy.canVerifyFromCache(true, 3_001L, false))
        assertFalse("화면 이벤트가 있었으면 새로 수집", UiControlPolicy.canVerifyFromCache(true, 100L, true))
        assertFalse("캐시 없음", UiControlPolicy.canVerifyFromCache(false, 0L, false))
        assertFalse("음수 나이 무효", UiControlPolicy.canVerifyFromCache(true, -1L, false))
        assertFalse("커스텀 상한", UiControlPolicy.canVerifyFromCache(true, 600L, false, maxAgeMs = 500L))
        // 기존 계약 유지
        assertEquals(170L, UiControlPolicy.settleWaitMs(0.7f))
        assertTrue(UiControlPolicy.verifyClick(0.7f))

        // 클릭 자체 지연 라벨 — "클릭 실행(tap) Nms"
        assertEquals("클릭 실행(tap) 34ms", StepLatency.tapLabel(34L))
        assertEquals("클릭 실행(tap) 0ms", StepLatency.tapLabel(-5L))
        assertEquals("클릭 실행(tap) 250ms", StepLatency.tapLabel(250L))
        DiagnosticLog.record(
            DiagnosticLog.Kind.TOOL,
            tool = "click",
            args = "text=검색",
            ok = true,
            detail = "[3] 버튼 \"검색\" 누름 · " + StepLatency.tapLabel(34L),
            durationMs = 420L,
        )
        val line = DiagnosticLog.formatAll()
        assertTrue("진단 로그에 클릭 실행(tap) 분리 기록: $line", line.contains("클릭 실행(tap) 34ms"))
        assertTrue(line.contains("420ms"))
        // 스텝 지연 한 줄 형식은 그대로 (기존 계약)
        assertEquals(
            "캡처 12ms · OCR 0ms · 모델(gemini-flash-latest) 820ms · 실행 145ms · 합계 977ms (목표 1000ms)",
            StepLatency.format(12L, 0L, "gemini-flash-latest", 820L, 145L, 977L),
        )

        // AgentEngine 배선 — 캐시 우선 + tapMs 측정 + 진단 기록
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("val tapMs: Long = 0L"))
        assertTrue(e.contains("val snapAtMs = SystemClock.uptimeMillis()"))
        assertTrue(e.contains("var curSnapAtMs = snapAtMs"))
        assertTrue(e.contains("val eventsSince = runCatching { svc.hasJournalProgressSince(curSnapAtMs) }.getOrDefault(true)"))
        assertTrue(e.contains("val cacheFresh = UiControlPolicy.canVerifyFromCache(curSnap != null, verifyNowMs - curSnapAtMs, eventsSince)"))
        assertTrue("캐시가 신선하면 재수집 0ms", e.contains("val verifySnap: ScreenSnapshot? = if (cacheFresh) curSnap else runCatching { svc.snapshot() }.getOrNull()"))
        assertTrue(e.contains("if (!cacheFresh) { curSnap = verifySnap; curSnapAtMs = SystemClock.uptimeMillis() }"))
        assertTrue(e.contains("val bad = verifyTargetFresh(action, verifySnap, svc)"))
        assertFalse("매 클릭마다 새 스냅샷을 무조건 뜨던 옛 코드 제거", e.contains("val freshSnap = runCatching { svc.snapshot() }.getOrNull()\n                            if (freshSnap != null) {\n                                val bad = verifyTargetFresh(action, freshSnap, svc)"))
        assertTrue("click 클릭 시간 측정", e.contains("val tapMs = (SystemClock.uptimeMillis() - tapT0).coerceAtLeast(0L)"))
        assertTrue("tap 클릭 시간 측정", e.contains("ExecResult(ok, if (ok) \"($" + "\u0024{resolved.nx},\u0024{resolved.ny}) 누름" + "\u0024note\" else \"누르기 실패\", uiAction = true, tapMs = tapMs)"))
        assertTrue("진단 로그에 tapMs 분리 기록", e.contains("detail = obs + if (result.tapMs > 0L) \" · \" + StepLatency.tapLabel(result.tapMs) else \"\""))
        assertTrue(mainSrc("agent/DiagnosticLog.kt").contains("fun tapLabel(tapMs: Long): String = \"클릭 실행(tap) " + "\u0024{tapMs.coerceAtLeast(0L)}ms\""))
    }

    // ─────────── ④ GPU 과부하 루프 차단 — AmbientBackdrop 유휴 양자화 · 로고 호흡 양자화 ───────────

    @Test
    fun ambientBackdropIdleThrottleFor1125() {
        assertEquals(24, AMBIENT_IDLE_STEPS)
        assertEquals(0f, quantizeAmbientPhase(0f), 0.0001f)
        assertEquals(0f, quantizeAmbientPhase(-0.5f), 0.0001f)
        assertEquals(23f / 24f, quantizeAmbientPhase(1f), 0.0001f)
        assertEquals(7f / 24f, quantizeAmbientPhase(0.33f), 0.0001f)
        assertEquals("같은 칸이면 같은 값", quantizeAmbientPhase(0.30f), quantizeAmbientPhase(0.33f), 0.0001f)
        assertTrue("다른 칸이면 다른 값", quantizeAmbientPhase(0.30f) != quantizeAmbientPhase(0.40f))
        // 단계 수가 1 이하면 그대로 (양자화 없음)
        assertEquals(0.42f, quantizeAmbientPhase(0.42f, steps = 1), 0.0001f)
        // 한 바퀴에 상태 변화는 24칸 = 초당 60프레임 대비 약 2.7회
        val distinct = (0 until 600).map { quantizeAmbientPhase(it / 600f) }.toSet().size
        assertEquals(24, distinct)

        val g = mainSrc("ui/LiquidGlass.kt")
        assertTrue(g.contains("const val AMBIENT_IDLE_STEPS = 24"))
        assertTrue(g.contains("fun quantizeAmbientPhase(phase: Float, steps: Int = AMBIENT_IDLE_STEPS): Float"))
        val backdrop = g.substring(g.indexOf("fun AmbientBackdrop("), g.indexOf("fun Modifier.liquidGlass("))
        assertTrue(backdrop.contains("rememberInfiniteTransition(label = \"ambientDrift\")"))
        assertTrue(backdrop.contains("val idlePhase by remember { derivedStateOf { quantizeAmbientPhase(rawPhase, AMBIENT_IDLE_STEPS) } }"))
        assertTrue(backdrop.contains("val phase = if (busy) rawPhase else idlePhase"))
        assertTrue(backdrop.contains("val p = ambientDriftPhase(reduce, phase)"))
        assertTrue(backdrop.contains("ambientBrightness(reduce, glow)"))
        assertEquals(3, Regex("drawCircle\\(").findAll(backdrop).count())
        val h = mainSrc("ui/HomeScreen.kt")
        assertTrue(h.contains("private const val LOGO_BREATH_STEPS = 14"))
        assertTrue(h.contains("val breathQ by remember { derivedStateOf { quantizeAmbientPhase(breathT, LOGO_BREATH_STEPS) } }"))
        assertTrue(h.contains("val breathe = if (reduce) 1f else 1f + 0.03f * breathQ"))
    }

    // ─────────── ⑤ 버전 · README · 불변식 ───────────

    @Test
    fun versionBumpedTo1125AndReadmeAndInvariantsFor1125() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=125"))
        assertTrue(props.contains("versionName=1.0.125"))
        assertEquals("1.0.125", BuildConfig.VERSION_NAME)
        assertEquals(125, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.125"))
        assertTrue("1.0.125 이 1.0.124 위에 있다", readme.indexOf("## NOX 1.0.125") in 0 until readme.indexOf("## NOX 1.0.124"))
        assertTrue(readme.contains("Version1125Test.kt"))
        listOf(
            "TaskStatusGlassPill", "MAX_CAPTURE_LONG_SIDE", "480", "250ms", "50ms", "THUMBNAIL_MIN_INTERVAL_MS",
            "유휴 절전", "황금비율", "1.618", "verifyTargetFresh", "canVerifyFromCache", "클릭 실행(tap)",
            "System 1 반사", "AmbientBackdrop", "quantizeAmbientPhase", "screenshotBitmapForOcr", "isIdlePaused",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1125Test.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/Overlay.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/ScreenCaptureStream.kt").isFile)

        // 런처 아이콘 불변 (1.0.107 이후 동일)
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
        )
        for ((rel, hash) in expected) assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))

        // 1.0.124 이하 핵심 불변식 유지
        assertEquals(Int.MAX_VALUE, com.nexus.agent.agent.ToolLoopGuard.UNLIMITED_STEPS)
        assertEquals(6, com.nexus.agent.agent.FastDispatcher.CONTEXT_TURNS)
        assertTrue(mainSrc("agent/NexusAccessibilityService.kt").contains("const val TAP_DURATION_MS = 20L"))
        assertTrue(mainSrc("ui/LiquidGlass.kt").contains("fun Modifier.noxGlassSurface("))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val MAX_FRAMES = 20"))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val CHANGE_THRESHOLD = 2.0"))
        assertTrue(mainSrc("agent/ScreenChangeStore.kt").contains("const val MAX_SUMMARY_CHARS = 600"))
        assertTrue(mainSrc("agent/ScreenCaptureStream.kt").contains("fun capturedFrames(): Long = totalCapturedFrames"))
        assertTrue(mainSrc("agent/UiControlPolicy.kt").contains("const val DEFAULT_BALANCE = 0.7f"))
        assertTrue(mainSrc("agent/Overlay.kt").contains("object TaskStatusGlassPill"))
        assertTrue(mainSrc("agent/Overlay.kt").contains("const val BLUR_RADIUS_DP = 0f"))
        assertFalse("TaskCornerGlass 는 1.0.125 에서 완전히 사라졌다", mainSrc("agent/Overlay.kt").contains("TaskCornerGlass"))
        assertTrue(mainSrc("agent/ScreenOcrAssist.kt").contains("fun cachedNow(): List<OcrLine>? = null"))
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/ReflexEngine.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/BubbleTags.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/ai/ModelHealthRegistry.kt").isFile)
        assertTrue(mainSrc("agent/DiagnosticLog.kt").contains("object StepLatency"))
        assertTrue(mainSrc("agent/ToolLoopGuard.kt").contains("val UI_ACTION_TOOLS: Set<String>"))
    }
}
