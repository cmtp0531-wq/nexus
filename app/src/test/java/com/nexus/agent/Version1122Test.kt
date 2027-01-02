package com.nexus.agent

import com.nexus.agent.agent.AgentNotes
import com.nexus.agent.agent.ChecklistPlan
import com.nexus.agent.agent.DiagnosticLog
import com.nexus.agent.agent.FrameDiff
import com.nexus.agent.agent.NormalizedRect
import com.nexus.agent.agent.OcrCoordinateMapper
import com.nexus.agent.agent.OcrLine
import com.nexus.agent.agent.RawOcrLine
import com.nexus.agent.agent.Rgb
import com.nexus.agent.agent.ScreenChangeStore
import com.nexus.agent.agent.ScreenSnapshotFormatter
import com.nexus.agent.agent.SnapNode
import com.nexus.agent.agent.ToolLoopGuard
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
 * NOX 1.0.122 — MediaProjection 고속 변화 감지 링 버퍼 + 진짜 한글·영어 ML Kit 온디바이스 OCR + 화면 변화 저장소
 *  · ① 온디바이스 한글·영어 OCR (MlKitScreenOcrEngine · OcrCoordinateMapper · text-recognition-korean:16.0.1)
 *  · ② MediaProjection + ImageReader 고속 변화 감지 링 버퍼 (ScreenChangeStore · ScreenCaptureStream)
 *  · ③ 진단 로그 2탭 (실행 로그 / 변화 프레임) · 썸네일 · 비우기 확인 팝업
 *  · ④ 버전 1.0.122 · README · Version1122Test.kt
 */
class Version1122Test {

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
    }

    @After
    fun tearDown() {
        ScreenChangeStore.clear()
    }

    // ─────────── helpers ───────────

    /** w×h 그리드(셀별 r,g,b 3연속) — [cell] 로 셀 색을 정한다 */
    private fun gridOf(w: Int, h: Int, cell: (x: Int, y: Int) -> Rgb): IntArray {
        val out = IntArray(w * h * 3)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = cell(x, y)
                val i = (y * w + x) * 3
                out[i] = c.r
                out[i + 1] = c.g
                out[i + 2] = c.b
            }
        }
        return out
    }

    private fun uniform(r: Int, g: Int, b: Int, w: Int = 16, h: Int = 16): IntArray = gridOf(w, h) { _, _ -> Rgb(r, g, b) }

    private fun whiteQuadrant(): FrameDiff {
        val prev = uniform(0, 0, 0)
        val curr = gridOf(16, 16) { x, y -> if (x < 8 && y < 8) Rgb(255, 255, 255) else Rgb(0, 0, 0) }
        return ScreenChangeStore.computeFrameDiff(prev, curr)
    }

    // ─────────── ① 변화 없는 프레임 필터링 · diff 정확성 ───────────

    @Test
    fun unchangedAndSmallFramesAreFilteredOut100PercentFor1122() {
        // 똑같은 화면 → diffPercent 0 · 영역 없음
        val same = ScreenChangeStore.computeFrameDiff(uniform(10, 20, 30), uniform(10, 20, 30))
        assertEquals(0.0, same.diffPercent, 0.0001)
        assertEquals(0.0, same.mad, 0.0001)
        assertEquals(0, same.changedCells)
        assertNull(same.changedRegion)
        assertEquals(Rgb(10, 20, 30), same.avgRgb)
        assertNull("변화 0 프레임은 저장 0", ScreenChangeStore.add(1000L, same, byteArrayOf(1, 2, 3)))

        // 아주 작은 변화(한 셀 +9) → diffPercent 0.005% < 2.0% → 저장 0
        val prev = uniform(0, 0, 0)
        val tiny = gridOf(16, 16) { x, y -> if (x == 3 && y == 4) Rgb(9, 0, 0) else Rgb(0, 0, 0) }
        val small = ScreenChangeStore.computeFrameDiff(prev, tiny)
        assertTrue("임계값 미만: ${small.diffPercent}", small.diffPercent < ScreenChangeStore.CHANGE_THRESHOLD)
        assertNull(ScreenChangeStore.add(1001L, small))
        assertEquals("저장 0건", 0, ScreenChangeStore.size())
        assertTrue(ScreenChangeStore.snapshot().isEmpty())
        assertEquals("화면 변화 없음", ScreenChangeStore.toPromptSummary())

        // 기본 임계값은 2.0% · 링 버퍼는 1.0.127 부터 120건 · 썸네일 상한 64KB
        assertEquals(2.0, ScreenChangeStore.CHANGE_THRESHOLD, 0.0001)
        assertEquals(120, ScreenChangeStore.MAX_FRAMES)
        assertEquals(64 * 1024, ScreenChangeStore.MAX_THUMBNAIL_BYTES)
        assertEquals(16, ScreenChangeStore.GRID_W)
        assertEquals(16, ScreenChangeStore.GRID_H)
    }

    @Test
    fun diffPercentChangedRegionAndAvgRgbAreExactFor1122() {
        // 검정 → 왼쪽 위 8×8 셀만 흰색(64셀) : MAD = 64*255/256 = 63.75 → 25.0%
        val q = whiteQuadrant()
        assertEquals(63.75, q.mad, 0.0001)
        assertEquals(25.0, q.diffPercent, 0.0001)
        assertEquals(64, q.changedCells)
        val r = q.changedRegion
        assertNotNull(r)
        assertEquals(0f, r!!.x1, 0.0001f)
        assertEquals(0f, r.y1, 0.0001f)
        assertEquals(0.5f, r.x2, 0.0001f)
        assertEquals(0.5f, r.y2, 0.0001f)
        assertEquals(Rgb(255, 255, 255), q.avgRgb)

        // 4×4 그리드에서 (1,1) 셀 하나만 빨강 : MAD = 255/48 = 5.3125 → 2.083% (임계값 2.0% 이상 → 저장)
        val prev = uniform(0, 0, 0, 4, 4)
        val curr = gridOf(4, 4) { x, y -> if (x == 1 && y == 1) Rgb(255, 0, 0) else Rgb(0, 0, 0) }
        val one = ScreenChangeStore.computeFrameDiff(prev, curr, 4, 4)
        assertEquals(255.0 / 48.0, one.mad, 0.0001)
        assertEquals(255.0 / 48.0 / 255.0 * 100.0, one.diffPercent, 0.0001)
        assertTrue(one.diffPercent >= ScreenChangeStore.CHANGE_THRESHOLD)
        assertEquals(1, one.changedCells)
        assertEquals(NormalizedRect(0.25f, 0.25f, 0.5f, 0.5f), one.changedRegion)
        assertEquals(Rgb(255, 0, 0), one.avgRgb)

        // 바뀐 셀 두 개(빨강·파랑)의 평균 RGB = (127, 0, 127)
        val two = gridOf(4, 4) { x, y ->
            when {
                x == 0 && y == 0 -> Rgb(255, 0, 0)
                x == 3 && y == 3 -> Rgb(0, 0, 254)
                else -> Rgb(0, 0, 0)
            }
        }
        val d2 = ScreenChangeStore.computeFrameDiff(prev, two, 4, 4)
        assertEquals(2, d2.changedCells)
        assertEquals(NormalizedRect(0f, 0f, 1f, 1f), d2.changedRegion)
        assertEquals(Rgb(127, 0, 127), d2.avgRgb)

        // 잘못된 입력은 변화 없음으로 안전 처리
        val bad = ScreenChangeStore.computeFrameDiff(IntArray(0), IntArray(0))
        assertEquals(0.0, bad.diffPercent, 0.0001)
        assertNull(bad.changedRegion)
    }

    // ─────────── ② 링 버퍼 20건 · 썸네일 상한 · OCR 상한 · clear ───────────

    @Test
    fun ringBufferKeepsOnlyLatest20ChangedFramesFor1122() {
        val diff = whiteQuadrant()
        val total = ScreenChangeStore.MAX_FRAMES + 5
        var stored = 0
        for (i in 0 until total) {
            val f = ScreenChangeStore.add(1000L + i, diff, byteArrayOf(i.toByte()), listOf(OcrLine("확인 $i", 10, 20, 110, 60)))
            assertNotNull(f)
            if (f != null) stored++
        }
        assertEquals(total, stored)
        assertEquals(ScreenChangeStore.MAX_FRAMES, ScreenChangeStore.size())
        val snap = ScreenChangeStore.snapshot()
        assertEquals(ScreenChangeStore.MAX_FRAMES, snap.size)
        assertEquals("가장 오래된 5건 밀어냄", 1005L, snap.first().timestampMs)
        assertEquals("최신", (1000L + total - 1), snap.last().timestampMs)
        assertEquals("id 6부터", 6L, snap.first().id)
        assertEquals("최신 id까지", total.toLong(), snap.last().id)
        assertEquals(snap.map { it.id }.distinct().size, snap.size)
        assertTrue(snap.zipWithNext().all { (a, b) -> a.id < b.id })

        // 변화 없는 프레임은 링 버퍼에 아무 영향 없음
        val same = ScreenChangeStore.computeFrameDiff(uniform(0, 0, 0), uniform(0, 0, 0))
        assertNull(ScreenChangeStore.add(2000L, same))
        assertEquals(ScreenChangeStore.MAX_FRAMES, ScreenChangeStore.size())
        assertEquals((1000L + total - 1), ScreenChangeStore.snapshot().last().timestampMs)

        // clear() 하면 모두 비워지고 번호가 다시 1부터
        ScreenChangeStore.clear()
        assertEquals(0, ScreenChangeStore.size())
        assertTrue(ScreenChangeStore.snapshot().isEmpty())
        assertEquals("화면 변화 없음", ScreenChangeStore.toPromptSummary())
        val fresh = ScreenChangeStore.add(3000L, diff)
        assertNotNull(fresh)
        assertEquals(1L, fresh!!.id)
    }

    @Test
    fun thumbnailCapOcrCapAndPromptSummaryFor1122() {
        val diff = whiteQuadrant()
        val maxBytes = ByteArray(ScreenChangeStore.MAX_THUMBNAIL_BYTES) { 7 }
        val overBytes = ByteArray(ScreenChangeStore.MAX_THUMBNAIL_BYTES + 1) { 9 }
        val over = ScreenChangeStore.add(10L, diff, overBytes)
        assertNotNull(over)
        assertTrue("상한 초과 썸네일은 버림", over!!.thumbnailBytes.isEmpty())
        val ok = ScreenChangeStore.add(20L, diff, maxBytes)
        assertNotNull(ok)
        assertEquals("상한 이하 썸네일은 유지", ScreenChangeStore.MAX_THUMBNAIL_BYTES, ok!!.thumbnailBytes.size)

        // OCR 줄은 빈 글자 제거 + MAX_OCR_LINES 상한
        val many = (0 until 30).map { OcrLine("줄$it", 0, it, 100, it + 10) } + OcrLine("   ", 0, 0, 10, 10)
        val withOcr = ScreenChangeStore.add(30L, diff, ByteArray(0), many)
        assertNotNull(withOcr)
        assertEquals(ScreenChangeStore.MAX_OCR_LINES, withOcr!!.ocrLines.size)
        assertTrue(withOcr.ocrLines.none { it.text.isBlank() })
        assertEquals("줄0", withOcr.ocrLines.first().text)

        // toPromptSummary — 최신순 · 최근 limit 건 · 시각/변화율/영역/RGB/OCR 요약
        ScreenChangeStore.clear()
        val ts = 1_700_000_000_000L
        for (i in 0 until 5) {
            ScreenChangeStore.add(
                ts + i * 1000L,
                diff,
                ByteArray(0),
                if (i == 4) listOf(OcrLine("확인", 100, 100, 200, 140), OcrLine("취소", 300, 100, 400, 140)) else emptyList(),
            )
        }
        val summary = ScreenChangeStore.toPromptSummary(3)
        val lines = summary.split("\n")
        assertEquals("헤더 + 최근 3건", 4, lines.size)
        assertEquals("[화면 변화 저장소] 최근 3건 / 전체 5건", lines[0])
        assertTrue("최신 프레임이 먼저: ${lines[1]}", lines[1].contains(ScreenChangeStore.formatTime(ts + 4000L)))
        assertTrue(lines[1].contains("25.0%"))
        assertTrue(lines[1].contains("영역 x 0~50% · y 0~50%"))
        assertTrue(lines[1].contains("평균 RGB(255, 255, 255)"))
        assertTrue(lines[1].contains("OCR \"확인\" \"취소\""))
        assertTrue(lines[2].contains(ScreenChangeStore.formatTime(ts + 3000L)))
        assertTrue(lines[3].contains(ScreenChangeStore.formatTime(ts + 2000L)))
        assertFalse("limit 보다 오래된 프레임은 안 나온다", summary.contains(ScreenChangeStore.formatTime(ts)))

        // 라벨 포맷
        assertEquals("x 25~50% · y 0~50%", ScreenChangeStore.regionLabel(NormalizedRect(0.25f, 0f, 0.5f, 0.5f)))
        assertEquals("없음", ScreenChangeStore.regionLabel(null))
        assertEquals("RGB(1, 2, 3)", ScreenChangeStore.rgbLabel(Rgb(1, 2, 3)))
        assertEquals("25.0%", ScreenChangeStore.percentLabel(25.0))
        assertEquals("2.1%", ScreenChangeStore.percentLabel(2.083333))
        assertTrue("시각 HH:mm:ss.SSS", Regex("\\d{2}:\\d{2}:\\d{2}\\.\\d{3}").matches(ScreenChangeStore.formatTime(ts)))
    }

    // ─────────── ③ OCR 좌표 역환산 · ScreenSnapshot [OCR] 병합 ───────────

    @Test
    fun ocrCoordinateMapperInverseScalesToOriginalPixelsFor1122() {
        // 절반(0.5x) 이미지 540×1200 → 원본 1080×2400 : 좌표 ×2
        val raw = listOf(
            RawOcrLine("  확인   취소 ", 100, 200, 260, 240, 0.9f),
            RawOcrLine("   ", 0, 0, 10, 10),
            RawOcrLine("깨진상자", 100, 100, 100, 140),
            RawOcrLine("바깥", -50, -30, 600, 1300, 1.7f),
        )
        val mapped = OcrCoordinateMapper.toOcrLines(raw, 540, 1200, 1080, 2400)
        assertEquals("빈 글자·깨진 상자 제외", 2, mapped.size)
        val first = mapped[0]
        assertEquals("확인 취소", first.text)
        assertEquals(200, first.left)
        assertEquals(400, first.top)
        assertEquals(520, first.right)
        assertEquals(480, first.bottom)
        assertEquals(0.9f, first.confidence, 0.0001f)
        val second = mapped[1]
        assertEquals("원본 범위로 자름", 0, second.left)
        assertEquals(0, second.top)
        assertEquals(1080, second.right)
        assertEquals(2400, second.bottom)
        assertEquals("confidence 0..1 로 자름", 1f, second.confidence, 0.0001f)

        // 최대 줄 수 상한
        val many = (0 until 60).map { RawOcrLine("글자$it", 10, 10 + it * 20, 200, 30 + it * 20) }
        assertEquals(ScreenSnapshotFormatter.MAX_OCR_LINES, OcrCoordinateMapper.toOcrLines(many, 540, 1200, 1080, 2400).size)

        // 잘못된 크기 → 빈 목록
        assertTrue(OcrCoordinateMapper.toOcrLines(raw, 0, 1200, 1080, 2400).isEmpty())
        assertTrue(OcrCoordinateMapper.toOcrLines(raw, 540, 1200, 0, 2400).isEmpty())

        // ScreenSnapshot 에 [OCR] 줄로 자동 병합 — 중심 (360,440) · 본문 구역
        val nodes = listOf(
            SnapNode(0, "보내기", left = 860, top = 2050, right = 1060, bottom = 2150, clickable = true),
        )
        val snapshot = ScreenSnapshotFormatter.format(
            nodes = nodes, screenW = 1080, screenH = 2400, frontApp = "com.example.app",
            ocr = mapped,
        )
        assertTrue(
            "OCR 병합 형식: ${snapshot.text}",
            Regex("\\[\\d+] OCR \"확인 취소\" @\\(360,440\\)").containsMatchIn(snapshot.text),
        )
        assertTrue(snapshot.orderedSourceIds.any { it < 0 })
    }

    @Test
    fun mlKitOcrEngineAndDependencyFor1122() {
        val gradle = src("app/build.gradle.kts")
        assertTrue(gradle.contains("com.google.mlkit:text-recognition-korean:16.0.1"))

        val engine = mainSrc("agent/MlKitScreenOcrEngine.kt")
        assertTrue(engine.contains("class MlKitScreenOcrEngine("))
        assertTrue(engine.contains(": ScreenOcrEngine"))
        assertTrue(engine.contains("KoreanTextRecognizerOptions.Builder().build()"))
        assertTrue(engine.contains("TextRecognition.getClient("))
        assertTrue(engine.contains("const val DOWNSCALE = 0.5f"))
        assertTrue(engine.contains("const val OCR_TIMEOUT_MS = 900L"))
        assertTrue(engine.contains("Tasks.await(task, OCR_TIMEOUT_MS, TimeUnit.MILLISECONDS)"))
        assertTrue(engine.contains("OcrCoordinateMapper.toOcrLines("))
        assertTrue(engine.contains("fun recognizeBitmap("))
        assertTrue(engine.contains("Bitmap.createScaledBitmap(bitmap, sw, sh, true)"))
        assertTrue("실패 시 빈 목록", engine.contains("getOrElse { emptyList() }"))

        val mapper = mainSrc("agent/OcrCoordinateMapper.kt")
        assertFalse("순수 Kotlin — android import 없음", mapper.contains("import android."))
        assertTrue(mapper.contains("object OcrCoordinateMapper"))
        assertTrue(mapper.contains("data class RawOcrLine"))

        // 기존 400ms 스로틀 OCR 보조 · ScreenSnapshot 병합 경로 유지
        val assist = mainSrc("agent/ScreenOcrAssist.kt")
        assertTrue(assist.contains("interface ScreenOcrEngine"))
        assertTrue(assist.contains("const val THROTTLE_MS = 400L"))
        assertTrue(assist.contains("fun attach(e: ScreenOcrEngine?)"))
        val model = mainSrc("agent/ScreenModel.kt")
        assertTrue(model.contains("ScreenOcrAssist.lines()"))
        assertTrue(model.contains("ScreenSnapshotFormatter.format("))
        assertTrue("AI 프롬프트에 최근 변화 타임라인 합침", model.contains("ScreenChangeStore.toPromptSummary(3)"))
        assertTrue(src("app/src/main/java/com/nexus/agent/agent/ScreenSnapshot.kt").contains("isOcr -> \"OCR\""))
    }

    // ─────────── ④ ScreenCaptureStream · ScreenChangeStore 소스 불변식 ───────────

    @Test
    fun screenCaptureStreamAndStoreSourceFor1122() {
        val store = mainSrc("agent/ScreenChangeStore.kt")
        assertFalse("순수 Kotlin — android import 없음", store.contains("import android."))
        assertTrue(store.contains("object ScreenChangeStore"))
        assertTrue(store.contains("const val MAX_FRAMES = 120"))
        assertTrue(store.contains("const val CHANGE_THRESHOLD = 2.0"))
        assertTrue(store.contains("const val MAX_THUMBNAIL_BYTES = 64 * 1024"))
        assertTrue(store.contains("data class ChangedFrame("))
        assertTrue(store.contains("fun computeFrameDiff("))
        assertTrue(store.contains("fun toPromptSummary(limit: Int = SUMMARY_LIMIT): String"))
        assertTrue(store.contains("if (diff.diffPercent < threshold) return null"))
        assertTrue("디스크 저장 없음", !store.contains("FileOutputStream") && !store.contains("openFileOutput"))

        val stream = mainSrc("agent/ScreenCaptureStream.kt")
        assertTrue(stream.contains("object ScreenCaptureStream"))
        assertTrue(stream.contains("class ScreenCaptureService : Service()"))
        assertTrue(stream.contains("MediaProjectionManager"))
        assertTrue(stream.contains("ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)"))
        assertTrue(stream.contains("acquireLatestImage()"))
        assertTrue(stream.contains("createVirtualDisplay("))
        assertTrue(stream.contains("override fun onStop()"))
        assertTrue(stream.contains("val mp = projection"))
        assertTrue(stream.contains("runCatching { mp?.stop() }"))
        assertTrue(stream.contains("runCatching { ir?.close() }"))
        assertTrue(stream.contains("ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION"))
        assertTrue(stream.contains("if (diff.diffPercent < ScreenChangeStore.CHANGE_THRESHOLD) return"))
        assertTrue(stream.contains("ScreenChangeStore.add(System.currentTimeMillis(), diff, thumb, ocr)"))
        assertTrue(stream.contains("ScreenOcrAssist.attach(ocrEngine)"))
        assertTrue(stream.contains("ScreenOcrAssist.attach(null)"))
        assertTrue(stream.contains("const val THUMBNAIL_MAX_SIDE = 320"))
        assertTrue(stream.contains("Bitmap.CompressFormat.JPEG"))

        val manifest = src("app/src/main/AndroidManifest.xml")
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION"))
        assertTrue(manifest.contains("android:name=\".agent.ScreenCaptureService\""))
        assertTrue(manifest.contains("android:foregroundServiceType=\"mediaProjection\""))

        // 미동의/해제 시 기존 takeScreenshot 경로는 그대로 남아 graceful fallback
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor"))
        assertTrue(svc.contains("suspend fun screenshotJpegB64("))
        assertTrue(svc.contains("suspend fun thumbnailGrid()"))
    }

    // ─────────── ⑤ 설정 화면 화면 공유 행 + 진단 로그 2탭 + 비우기 확인 팝업 ───────────

    @Test
    fun settingsScreenShareRowAndTwoTabDiagnosticViewerFor1122() {
        val hub = mainSrc("ui/SettingsHub.kt")
        // 화면 공유 시작/중지 안내 (권한 · 연동)
        assertTrue(hub.contains("\"고속 화면 변화 감지 (화면 공유)\""))
        assertTrue(hub.contains("nox_btn_screen_stream_start"))
        assertTrue(hub.contains("nox_btn_screen_stream_stop"))
        assertTrue(hub.contains("nox_btn_screen_stream_view"))
        assertTrue(hub.contains("ScreenCaptureStream.running.collectAsState()"))
        assertTrue(hub.contains("ScreenCaptureStream.start(activity, res.resultCode, data)"))
        assertTrue(hub.contains("ScreenCaptureStream.stop(activity)"))
        assertTrue(hub.contains("createScreenCaptureIntent()"))
        assertTrue(hub.contains("ActivityResultContracts.StartActivityForResult()"))
        assertTrue(hub.contains("DiagnosticTabRequest.requestFrames()"))

        // 진단 로그 화면 — 기존 시그니처·접근성 ID 유지 + 2탭
        assertTrue(hub.contains("fun DiagnosticLogScreen(activity: MainActivity, go: (Screen) -> Unit)"))
        assertTrue(hub.contains("noxA11y(\"nox_diagnostics_root\", \"진단 로그 화면\")"))
        assertTrue(hub.contains("\"실행 로그\" to \"nox_diag_tab_logs\""))
        assertTrue(hub.contains("\"변화 프레임\" to \"nox_diag_tab_frames\""))
        assertTrue(hub.contains("nox_diag_tab_logs"))
        assertTrue(hub.contains("nox_diag_tab_frames"))
        assertTrue(hub.contains("ScreenChangeStore.snapshot()"))
        assertTrue(hub.contains("ScreenChangeStore.clear()"))
        assertTrue(hub.contains("nox_btn_frames_clear"))
        assertTrue(hub.contains("nox_btn_frames_copy"))
        assertTrue(hub.contains("\"변화 프레임을 비울까요?\""))
        assertTrue(hub.contains("ScreenChangeStore.percentLabel(f.diffPercent)"))
        assertTrue(hub.contains("ScreenChangeStore.regionLabel(f.changedRegion)"))
        assertTrue(hub.contains("ScreenChangeStore.rgbLabel(f.avgRgb)"))
        assertTrue(hub.contains("ScreenChangeStore.formatTime(f.timestampMs)"))
        assertTrue(hub.contains("[OCR] \${o.text} @("))
        assertTrue(hub.contains("BitmapFactory.decodeByteArray(bytes, 0, bytes.size)"))
        assertTrue(hub.contains("Image(bitmap = img, contentDescription = \"변화 프레임 썸네일\""))
        assertTrue(hub.contains("nox_change_frame_\${f.id}"))
        assertTrue(hub.contains("noxGlassSurface"))

        // 기존 1.0.120 진단 로그 기능 유지
        assertTrue(hub.contains("DiagnosticLog.Filter.values().forEach"))
        assertTrue(hub.contains("nox_diag_filter_\${f.name.lowercase()}"))
        assertTrue(hub.contains("ClipData.newPlainText(\"NOX 진단 로그\""))
        assertTrue(hub.contains("DiagnosticLog.clear()"))
        assertTrue(hub.contains("nox_btn_diag_copy"))
        assertTrue(hub.contains("nox_btn_diag_clear"))
        assertTrue(hub.contains("\"진단 로그를 비울까요?\""))
        assertTrue(hub.contains("nox_settings_row_diagnostics"))

        // 새 UI 코드에 이모티콘 0개 (진단 로그 화면 + 썸네일)
        val diagBlock = hub.substringAfter("fun DiagnosticLogScreen(").substringBefore("private fun FrameThumbnail(")
        val emoji = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]|[☀-➿]")
        assertFalse("진단 로그·변화 프레임 화면 이모티콘 0개", emoji.containsMatchIn(diagBlock))
        assertFalse("변환 썸네일 이모티콘 0개", emoji.containsMatchIn(hub.substringAfter("private fun FrameThumbnail(").take(1200)))

        // DiagnosticLog 링 버퍼는 150건 그대로
        assertEquals(150, DiagnosticLog.MAX_EVENTS)
        DiagnosticLog.clear()
        DiagnosticLog.record(DiagnosticLog.Kind.INFO, tool = "test", detail = "1.0.122 진단 로그 유지")
        assertEquals(1, DiagnosticLog.size())
        DiagnosticLog.clear()
    }

    // ─────────── ⑥ 버전 · README · 이전 불변식 ───────────

    @Test
    fun versionBumpedTo1122AndReadmeAndInvariantsFor1122() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=127"))
        assertTrue(props.contains("versionName=1.0.127"))
        assertEquals("1.0.127", BuildConfig.VERSION_NAME)
        assertEquals(127, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.122"))
        assertTrue("1.0.122 이 1.0.121 위에 있다", readme.indexOf("## NOX 1.0.122") in 0 until readme.indexOf("## NOX 1.0.121"))
        assertTrue(readme.contains("Version1122Test.kt"))
        listOf(
            "ScreenChangeStore", "MlKitScreenOcrEngine", "ScreenCaptureStream", "OcrCoordinateMapper",
            "text-recognition-korean:16.0.1", "MAX_FRAMES", "CHANGE_THRESHOLD", "변화 프레임",
            "FOREGROUND_SERVICE_MEDIA_PROJECTION",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1122Test.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/ScreenChangeStore.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/ScreenCaptureStream.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/MlKitScreenOcrEngine.kt").isFile)
        assertTrue(rootFile("app/src/main/java/com/nexus/agent/agent/OcrCoordinateMapper.kt").isFile)

        // 런처 아이콘 불변 (1.0.107 이후 동일)
        val expected = mapOf(
            "mipmap-anydpi-v26/ic_launcher.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-anydpi-v26/ic_launcher_round.xml" to "ada31da9e23f4520f3753e71ca23799a107431473daa3774b6cecac26847260c",
            "mipmap-hdpi/ic_launcher.png" to "d9197192c7efd0d7da3fbea4eb9658a389550204aef935997110484750507997",
            "mipmap-xxxhdpi/ic_launcher.png" to "4ffeb6a00e8d618b0f5a386f223f0945e333222f0104fd720924ce365d317977",
        )
        for ((rel, hash) in expected) assertEquals("런처 아이콘 불변: $rel", hash, sha256(resFile(rel)))

        // 1.0.121 이하 핵심 불변식 유지
        assertEquals(Int.MAX_VALUE, ToolLoopGuard.UNLIMITED_STEPS)
        assertEquals(ToolLoopGuard.UNLIMITED_STEPS, ToolLoopGuard.HARD_MAX_STEPS)
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("const val TAP_DURATION_MS = 20L"))
        val lg = mainSrc("ui/LiquidGlass.kt")
        assertTrue(lg.contains("fun Modifier.noxGlassSurface("))
        val tl = mainSrc("agent/ToolLoopGuard.kt")
        assertTrue(tl.contains("val UI_ACTION_TOOLS: Set<String>"))
        assertTrue(tl.contains("val PHASE_EXEMPT_TOOLS: Set<String>"))
        assertTrue(tl.contains("fun resetForNextPhase()"))
        assertTrue(mainSrc("agent/DiagnosticLog.kt").isNotEmpty())
        assertTrue(mainSrc("agent/DeviceModelPolicy.kt").isNotEmpty())
        assertTrue(mainSrc("agent/TaskScreenGuard.kt").isNotEmpty())
        assertTrue(mainSrc("agent/ScreenSnapshot.kt").isNotEmpty())
        val notes = AgentNotes()
        assertTrue(notes.add("1.0.122 작업 메모 불변식", AgentNotes.TAG_FACT, 1))
        assertEquals(1, notes.size)
        assertNotNull(ChecklistPlan.parse("{\"steps\":[{\"title\":\"테스트\",\"targetApp\":\"NOX\"}]}", "테스트"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("testTagsAsResourceId = true"))
        assertTrue(mainSrc("ui/HomeScreen.kt").contains("nox_input_bar"))
        assertTrue(mainSrc("ui/MainActivity.kt").contains("Screen.DIAGNOSTICS -> DiagnosticLogScreen(activity, go)"))
    }
}
