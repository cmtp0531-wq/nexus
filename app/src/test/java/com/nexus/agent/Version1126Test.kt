package com.nexus.agent

import com.nexus.agent.agent.LoopGuard
import com.nexus.agent.agent.OcrLine
import com.nexus.agent.agent.OcrOnDemandPolicy
import com.nexus.agent.agent.ScreenSnapshotFormatter
import com.nexus.agent.agent.ScreenSnapshot
import com.nexus.agent.agent.SnapNode
import com.nexus.agent.agent.SnapWindow
import com.nexus.agent.agent.ScreenCaptureStream
import com.nexus.agent.agent.ScreenReader
import com.nexus.agent.agent.TaskProgressUi
import com.nexus.agent.agent.TaskStatusGlassPill
import com.nexus.agent.agent.maxElementIndex
import com.nexus.agent.ai.ErrType
import com.nexus.agent.ai.ModelAutoOffPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import android.view.WindowManager

/**
 * NOX 1.0.126 — 화면 추출 전면 강화 + 버튼 번호·OCR 좌표 오류 박멸 · 하단 유리구슬 개선 · 스크롤 렉 절감 · 모델 자동 OFF
 *
 *  ① 버튼 번호 불일치 오류 박멸 — OCR 번호 ocrPoints 탭 · getOrNull 0-based 폴백 제거 · 1-based maxElementIndex 일치 ·
 *      0-based 범위 안내 제거 · verifyTargetFresh/배치 유효성에 OCR 번호 인정
 *  ② 화면 추출 강화 — RAW_LIMIT_MAIN >= 600 · POPUP/KEYBOARD 예산 분리 · MAX_TEXT 120 · MAX_NODES 200 ·
 *      stateDescription/tooltipText/paneTitle/error/rangeInfo 수집 · 역할 확장 · 중복 라벨 id:xxx 구별 · 희소 화면 즉석 OCR
 *  ③ 하단 유리구슬 — 고정 폭 280dp · 살짝 블러 5dp · 정지 버튼(■) · NOT_TOUCH_MODAL(터치 통과) · splitOverlayStatus
 *  ④ 잔여 렉 — 350ms/80ms/700ms · 반복 애니메이션 0 · LocalScrollLiteGlass 경량 모드 · ScrollEdgeFade 스로틀
 *  ⑤ 스크롤 렉 — liteInScroll · contentType · graphicsLayer 분리
 *  ⑥ 모델 자동 OFF — 401/403/404 즉시 · 오류 3회 · 지연 6초+ 2회 · 429 쿨다운만 · 마지막 1개 보호 · 사유 칩
 *  ⑦ 버전 1.0.126 · README
 */
class Version1126Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① 버튼 번호 불일치·OCR 좌표 탭 ───────────

    @Test
    fun buttonNumberAndOcrPointTapFor1126() {
        // OCR 번호도 orderedSourceIds 음수 + ocrPoints[표시번호] = 픽셀 좌표로 남는다
        val nodes = listOf(
            SnapNode(0, "보내기", left = 860, top = 2050, right = 1060, bottom = 2150, clickable = true),
            SnapNode(1, "검색", left = 40, top = 60, right = 160, bottom = 140, clickable = true),
        )
        val ocr = listOf(OcrLine("확인", 520, 880, 600, 940))
        val f = ScreenSnapshotFormatter.format(nodes, 1080, 2400, frontApp = "com.example.app", ocr = ocr)
        assertTrue("OCR 항목이 번호를 받는다", f.orderedSourceIds.any { it < 0 })
        assertTrue("ocrPoints 가 비어 있지 않다", f.ocrPoints.isNotEmpty())
        val entry = f.ocrPoints.entries.first()
        assertEquals("'확인' 글자와 정확한 픽셀 중심 좌표", 560, entry.value.x)
        assertEquals(910, entry.value.y)
        assertEquals("확인", entry.value.text)
        // 표시 번호는 [1]부터 연속이며 OCR 번호도 그 번호 그대로 저장된다
        assertTrue(entry.key >= ScreenSnapshotFormatter.FIRST_INDEX)
        val lineRegex = Regex("\\[${entry.key}] OCR \"확인\" @\\(560,910\\)")
        assertTrue("OCR 줄 번호와 ocrPoints 키가 일치: ${f.text}", lineRegex.containsMatchIn(f.text))

        // maxElementIndex — 접근성 요소 + OCR 항목 포함 실제 최대 표시 번호
        val snapForMax = ScreenSnapshot(emptyList(), f.text, "com.example.app", 0, 1080, 2400, false, ocrPoints = f.ocrPoints)
        assertEquals(f.ocrPoints.keys.maxOrNull(), snapForMax.maxElementIndex())

        // LoopGuard.isInvalidId — elements.size 가 아니라 maxElementIndex 를 받는다 (OCR 항목이 있어도 뒷번호가 유효)
        assertFalse("OCR 번호 포함 최대 번호까지는 유효", LoopGuard.isInvalidId(5, 5))
        assertTrue(LoopGuard.isInvalidId(6, 5))
        assertTrue(LoopGuard.isInvalidId(0, 5))
        assertTrue(LoopGuard.isInvalidId(-1, 5))
        assertEquals(200, LoopGuard.MAX_ELEMENTS)

        val e = mainSrc("agent/AgentEngine.kt")
        // elementAt: 위험한 getOrNull 폴백 제거 · 1-based 정확 일치
        assertTrue(e.contains("if (id < 1) return null"))
        assertTrue(e.contains("return snap.elements.firstOrNull { it.index == id }"))
        assertFalse("getOrNull(id) 0-based 오클릭 폴백 제거", Regex("elements\\.getOrNull\\((id|hit\\.index|sid|tid|nid)\\)").containsMatchIn(e))
        // click/long_click — ocrPoints 정확한 픽셀 좌표 즉시 탭
        assertTrue(e.contains("val ocrPt = if (idEl == null && idArg != null) snap?.ocrPoints?.get(idArg) else null"))
        assertTrue(e.contains("svc.longPress(ocrPt.x.toFloat(), ocrPt.y.toFloat())"))
        assertTrue(e.contains("svc.tap(ocrPt.x.toFloat(), ocrPt.y.toFloat())"))
        // 0-based 범위 안내 제거 · 1-based 안내 + 읽힌 요소 0개 안내
        assertFalse("0-based 범위 안내 [0]~[ 제거", e.contains("[0]~["))
        assertTrue(e.contains("현재 화면 요소 번호는 [1]~["))
        assertTrue(e.contains("snap?.maxElementIndex()"))
        assertTrue(e.contains("현재 화면에 읽힌 요소가 없음"))
        // 남아 있는 0-based 검사 제거
        assertFalse(e.contains("nid !in nextSnap.elements.indices"))
        assertTrue(e.contains("nextSnap.elements.none { it.index == nid } && nid !in nextSnap.ocrPoints.keys"))
        // LoopGuard.isInvalidId 에 실제 최대 표시 번호(maxElementIndex) 전달
        assertTrue(e.contains("LoopGuard.isInvalidId(actId, curSnap?.maxElementIndex() ?: 0)"))
        assertFalse(e.contains("LoopGuard.isInvalidId(actId, curSnap?.elements?.size ?: 0)"))
        // verifyTargetFresh — ocrPoints 번호 통과 + tap 재확인에 OCR 좌표 박스 포함
        assertTrue(e.contains("val ocrPt = if (id != null) fresh.ocrPoints[id] else null"))
        assertTrue(e.contains("fresh.ocrPoints.map { (num, pt) ->"))
        assertFalse(Regex("snapAfter\\.elements\\.getOrNull\\(id\\)").containsMatchIn(e))

        // QuickDevice.ScreenActions.find getOrNull 제거
        val q = mainSrc("agent/QuickDevice.kt")
        assertFalse(q.contains("snap.elements.getOrNull(hit.index)"))
        assertTrue(q.contains("snap.elements.firstOrNull { it.index == hit.index }"))

        // LoopGuard 소스
        val lg = mainSrc("agent/LoopGuard.kt")
        assertTrue(lg.contains("fun isInvalidId(id: Int?, maxIndex: Int): Boolean"))
        assertTrue(lg.contains("return id < 1 || id > maxIndex"))
        assertTrue(lg.contains("const val MAX_ELEMENTS = 200"))
    }

    // ─────────── ② 화면 추출 강화 ───────────

    @Test
    fun screenExtractionStrengthenedFor1126() {
        // 상수 — 수집 상한·텍스트 길이·예산
        assertEquals(120, ScreenSnapshotFormatter.MAX_TEXT)
        assertEquals(200, ScreenSnapshotFormatter.MAX_NODES)
        assertEquals(120, ScreenReader.MAX_TEXT)
        assertEquals(200, ScreenReader.MAX_ELEMENTS)
        assertTrue("RAW_LIMIT_MAIN >= 600", ScreenReader.RAW_LIMIT_MAIN >= 600)
        assertEquals(640, ScreenReader.RAW_LIMIT_MAIN)
        assertTrue("POPUP 예산 80~120", ScreenReader.RAW_LIMIT_POPUP in 80..120)
        assertTrue("KEYBOARD 예산 80~120", ScreenReader.RAW_LIMIT_KEYBOARD in 80..120)
        assertTrue(ScreenSnapshotFormatter.MAX_POPUP_NODES >= 80)
        assertTrue(ScreenSnapshotFormatter.MAX_BOTTOM_NODES >= 60)
        assertTrue(ScreenSnapshotFormatter.MAX_TOP_NODES >= 60)

        // 역할 정규화 확장 — hintRole 활용
        fun role(hint: String, clickable: Boolean = false, editable: Boolean = false, long: Boolean = false, heading: Boolean = false, range: String = ""): String =
            ScreenSnapshotFormatter.roleOf(
                SnapNode(0, "x", hintRole = hint, left = 0, top = 0, right = 10, bottom = 10, clickable = clickable, editable = editable, longClickable = long, heading = heading, rangeInfo = range),
            )
        assertEquals("입력창", role("입력창", editable = true))
        assertEquals("스위치", role("스위치", clickable = true))
        assertEquals("체크박스", role("체크박스", clickable = true))
        assertEquals("라디오", role("라디오", clickable = true))
        assertEquals("슬라이더", role("슬라이더"))
        assertEquals("슬라이더", role("", range = "값:50/100 (50%)"))
        assertEquals("탭", role("탭", clickable = true))
        assertEquals("제목", role("", heading = true))
        assertEquals("말풍선", role("", long = true))
        assertEquals("버튼", role("버튼"))
        assertEquals("버튼", role("아이콘", clickable = true))
        assertEquals("이미지", role("이미지"))
        assertEquals("목록", role("목록"))
        assertEquals("OCR", ScreenSnapshotFormatter.roleOf(SnapNode(-1000, "글자", left = 0, top = 0, right = 10, bottom = 10), isOcr = true))
        assertEquals("글자", role("글"))

        // 상태 필드가 한 줄에 반영된다 — [비활성] [제목] [선택됨] [오류:…] [범위:…]
        val n = SnapNode(
            0, "동의", hintRole = "체크박스", left = 10, top = 10, right = 110, bottom = 50,
            clickable = true, selected = true, enabled = false, heading = true,
            stateDescription = "켜짐", tooltipText = "동의하기", paneTitle = "설정",
            error = "필수 항목", rangeInfo = "값:50/100 (50%)", viewId = "chk_agree",
        )
        val line = ScreenSnapshotFormatter.line(7, n)
        assertTrue(line, line.startsWith("[7] 체크박스 \"동의\""))
        assertTrue("[선택됨]", line.contains("[선택됨]"))
        assertTrue("[비활성]", line.contains("[비활성]"))
        assertTrue("[제목]", line.contains("[제목]"))
        assertTrue(line.contains("[상태:켜짐]"))
        assertTrue(line.contains("[툴팁:동의하기]"))
        assertTrue(line.contains("[패널:설정]"))
        assertTrue(line.contains("[오류:필수 항목]"))
        assertTrue(line.contains("[범위:값:50/100 (50%)]"))
        // 중복 라벨이면 viewId 힌트 id:xxx
        val dup = ScreenSnapshotFormatter.line(3, SnapNode(0, "더보기", left = 0, top = 0, right = 10, bottom = 10, clickable = true, viewId = "btn_more"), duplicateLabel = true)
        assertTrue(dup, dup.contains("id:btn_more"))

        // 소스 불변식 — labelOf 접근성 필드 · 창별 예산 · ownPkg 수집 · 즉석 OCR
        val model = mainSrc("agent/ScreenModel.kt")
        assertTrue(model.contains("stateDescription"))
        assertTrue(model.contains("tooltipText"))
        assertTrue(model.contains("paneTitle"))
        assertTrue(model.contains("n.error"))
        assertTrue(model.contains("rangeTextOf(n)"))
        assertTrue(model.contains("const val RAW_LIMIT_MAIN = 640"))
        assertTrue(model.contains("const val RAW_LIMIT_POPUP = 120"))
        assertTrue(model.contains("const val RAW_LIMIT_KEYBOARD = 100"))
        assertTrue("창별 예산 분기", model.contains("walk(b.root, b.pkg, b.kind, rawElements, snapNodes, 0, snapNodes.size + budget)"))
        assertFalse("NOX 자기 화면 스킵 제거", model.contains("if (b.pkg == ownPkg && b.kind == SnapWindow.MAIN) continue"))
        assertTrue("ocrPoints 저장", model.contains("ocrPoints = ocrPoints"))
        val snap = mainSrc("agent/ScreenSnapshot.kt")
        assertTrue(snap.contains("data class ScreenPoint("))
        assertTrue(snap.contains("val ocrPoints: Map<Int, ScreenPoint> = emptyMap()"))
        assertTrue(snap.contains("fun ScreenSnapshot.maxElementIndex(): Int"))
        assertTrue(snap.contains("object OcrOnDemandPolicy"))
        assertFalse("순수 Kotlin 유지", snap.contains("import android."))

        // 즉석 OCR 정책
        assertTrue(OcrOnDemandPolicy.shouldRun(nodeCount = 3, ownAppInFront = false, hasCachedOcr = false, sinceLastMs = 1_000L))
        assertFalse("자주 호출 금지(1초 스로틀)", OcrOnDemandPolicy.shouldRun(3, false, false, 999L))
        assertFalse("캐시 OCR 있으면 건너뜀", OcrOnDemandPolicy.shouldRun(3, false, true, 2_000L))
        assertFalse("NOX 화면 제외", OcrOnDemandPolicy.shouldRun(3, true, false, 2_000L))
        assertFalse("요소 많으면 건너뜀", OcrOnDemandPolicy.shouldRun(9, false, false, 2_000L))
        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("OcrOnDemandPolicy.shouldRun("))
        assertTrue(e.contains("svc.screenshotBitmapForOcr()"))
        assertTrue(e.contains("ScreenOcrAssist.recognizeNow(bmp, bmp.width, bmp.height)"))
        val assist = mainSrc("agent/ScreenOcrAssist.kt")
        assertTrue(assist.contains("fun cachedLines(): List<OcrLine> = cached"))
        assertTrue(assist.contains("fun recognizeNow(bitmap: android.graphics.Bitmap, originalW: Int, originalH: Int): List<OcrLine>"))
        assertTrue(mainSrc("agent/MlKitScreenOcrEngine.kt").contains("override fun recognizeOnDemand("))
    }

    // ─────────── ③ 하단 유리구슬 개선 ───────────

    @Test
    fun glassPillReworkedFor1126() {
        // 고정 폭 280dp · 좁으면 화면폭-32dp 클램프
        assertEquals(280, TaskStatusGlassPill.FIXED_WIDTH_DP)
        assertEquals(32, TaskStatusGlassPill.SIDE_MARGIN_DP)
        assertEquals(280, TaskStatusGlassPill.pillWidthPx(1000, 1f))
        val w1 = TaskStatusGlassPill.pillWidthPx(1080, 2.5f)
        assertEquals((280 * 2.5f).toInt(), w1)
        val wSmall = TaskStatusGlassPill.pillWidthPx(600, 2.5f)
        assertEquals((600 - 32 * 2.5f).toInt(), wSmall)
        assertTrue("좁은 화면 클램프", wSmall < w1)

        // 살짝 블러 5dp
        assertEquals(5f, TaskStatusGlassPill.SUBTLE_BLUR_RADIUS_DP, 0f)
        assertEquals(5f, TaskStatusGlassPill.BLUR_RADIUS_DP, 0f)

        // 정지 버튼 터치 판정
        val dens = 2f
        val wpx = 560
        val hpx = 128
        val stopLeft = TaskStatusGlassPill.stopLeftPx(wpx, dens)
        assertTrue(TaskStatusGlassPill.isStopHit(stopLeft + 10f, hpx / 2f, wpx, hpx, dens))
        assertFalse("왼쪽 글자 영역은 정지 버튼 아님", TaskStatusGlassPill.isStopHit(50f, hpx / 2f, wpx, hpx, dens))

        // 터치 플래그 — NOT_TOUCHABLE 제거 + NOT_TOUCH_MODAL 유지 · API 31+ 블러 플래그
        val flags = TaskStatusGlassPill.WINDOW_FLAGS
        assertTrue((flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((flags and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0)
        assertTrue((flags and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
        assertTrue((flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) == 0)
        assertTrue("API 31+ 블러 플래그", (TaskStatusGlassPill.windowFlagsFor(31) and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0)
        assertTrue("API 30 은 블러 플래그 없음", (TaskStatusGlassPill.windowFlagsFor(30) and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0)

        // 두 줄 역할 엄격 분리 — 모델 상태 문구는 윗줄을 덮어쓰지 않는다
        assertTrue(TaskStatusGlassPill.isModelStatusText("모델 전환: gemini-pro → flash"))
        assertTrue(TaskStatusGlassPill.isModelStatusText("429 한도 · 다음 모델로 폴백"))
        assertTrue(TaskStatusGlassPill.isModelStatusText("한도 폴백 중"))
        assertTrue(TaskStatusGlassPill.isModelStatusText("재시도 중"))
        assertFalse("실제 행동은 모델 상태가 아니다", TaskStatusGlassPill.isModelStatusText("'검색' 클릭 중"))
        assertFalse(TaskStatusGlassPill.isModelStatusText("입력 중"))
        assertFalse(TaskStatusGlassPill.isModelStatusText("'모델' 클릭 중"))

        val lines1 = TaskStatusGlassPill.splitOverlayStatus("모델 전환: gemini-pro → flash-lite", "Gemini 2.5 Flash", "'검색' 클릭 중")
        assertEquals("윗줄은 직전 동작 유지", "'검색' 클릭 중", lines1.action)
        assertTrue("아랫줄에 모델 전환 문구", lines1.model.contains("모델 전환"))
        val lines2 = TaskStatusGlassPill.splitOverlayStatus("429 한도 폴백", "Gemini 2.5 Flash", "화면 분석 중")
        assertEquals("화면 분석 중", lines2.action)
        assertTrue(lines2.model.contains("429") || lines2.model.contains("한도"))
        val lines3 = TaskStatusGlassPill.splitOverlayStatus("한도 폴백 중", "Gemini 2.5 Flash", "입력 중")
        assertEquals("입력 중", lines3.action)
        assertTrue(lines3.model.contains("한도"))
        // 평상시는 그대로 동작/모델
        val lines4 = TaskStatusGlassPill.splitOverlayStatus("'편집' 클릭 중…", "Gemini 2.5 Flash Lite", "이전 동작")
        assertEquals("'편집' 클릭 중", lines4.action)
        assertEquals("Gemini 2.5 Flash Lite", lines4.model)
        // 긴 문구 자른다
        val lines5 = TaskStatusGlassPill.splitOverlayStatus("모델 전환: 아주아주아주아주아주아주아주 긴 이유", "M", "동작")
        assertTrue(lines5.model.length <= TaskStatusGlassPill.MODEL_MAX_CHARS)
        assertTrue(lines5.action.length <= TaskStatusGlassPill.ACTION_MAX_CHARS)

        // 소스 불변식
        val o = mainSrc("agent/Overlay.kt")
        assertTrue(o.contains("blurBehindRadius = dpf(TaskStatusGlassPill.SUBTLE_BLUR_RADIUS_DP).toInt()"))
        assertTrue(o.contains("TaskStatusGlassPill.pillWidthPx(sw, density)"))
        assertTrue("가변 폭 계산 제거", !o.contains("desiredWidthPx"))
        assertTrue("창 크기 갱신 제거", !o.contains("wm.updateViewLayout(win.view, win.params)"))
        assertTrue("정지 버튼 탭 → AgentEngine.stop()", o.contains("NexusApp.instance.agent.stop()"))
        assertTrue("정지 아이콘 Canvas 사각형", o.contains("canvas.drawRect(left + size / 2f - glyph / 2f"))
        assertTrue("긴 글자 말줄임 END", o.contains("TextUtils.TruncateAt.END"))
        assertTrue("두 줄 분리 호출", o.contains("TaskStatusGlassPill.splitOverlayStatus(s.status, prettyModel, lastPillAction)"))
        assertTrue("정지 눌림만 invalidate", o.contains("if (stopPressed || downOnStop) { stopPressed = false; downOnStop = false; invalidate() }"))
        // 1.0.129 — 주석에 적힌 금지 예시(ValueAnimator 등)는 코드가 아니므로 주석 줄을 뺀 코드에서만 루프를 확인한다
        val oCode = o.lines().filterNot { val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") }.joinToString("\n")
        assertFalse("반복 애니메이션 루프 없음", oCode.contains("ValueAnimator") || oCode.contains("postDelayed") || oCode.contains("rememberInfiniteTransition"))
        assertTrue("채팅바와 같은 스펙큘러/대각선/하단 림 토큰", o.contains("SPECULAR_TOP_ALPHA = 0.26f") && o.contains("DIAGONAL_TOP_ALPHA = 0.30f") && o.contains("BOTTOM_RIM_ALPHA = 0.16f"))
        assertTrue("FLOATING 틴트 알파 0.06", o.contains("TINT_ALPHA = 0.06f"))
        assertTrue("중앙 스크림 0.24", o.contains("SCRIM_ALPHA = 0.24f"))
    }

    // ─────────── ④ 잔여 렉 절감 · ⑤ 스크롤 렉 ───────────

    @Test
    fun residualAndScrollJankReductionFor1126() {
        assertEquals(350L, ScreenCaptureStream.MIN_PROCESS_INTERVAL_MS)
        assertEquals(80L, ScreenCaptureStream.REFLEX_MIN_PROCESS_INTERVAL_MS)
        assertEquals(700L, ScreenCaptureStream.THUMBNAIL_MIN_INTERVAL_MS)
        assertEquals(350L, ScreenCaptureStream.processIntervalMs(false))
        assertEquals(80L, ScreenCaptureStream.processIntervalMs(true))
        val stream = mainSrc("agent/ScreenCaptureStream.kt")
        assertTrue(stream.contains("const val MIN_PROCESS_INTERVAL_MS = 350L"))
        assertTrue(stream.contains("const val REFLEX_MIN_PROCESS_INTERVAL_MS = 80L"))
        assertTrue(stream.contains("const val THUMBNAIL_MIN_INTERVAL_MS = 700L"))
        // 캡처 스트림은 전용 HandlerThread 에서만 돈다 (메인 스레드 UI 갱신 없음)
        assertTrue(stream.contains("HandlerThread(\"nox-screen-stream\")"))
        assertFalse("메인 스레드 강제 UI 갱신 없음", stream.contains("runOnUiThread"))

        // 스크롤 리스트 경량 모드 — LocalScrollLiteGlass + liteInScroll
        val lg = mainSrc("ui/LiquidGlass.kt")
        assertTrue(lg.contains("val LocalScrollLiteGlass"))
        assertTrue(lg.contains("liteInScroll: Boolean = false"))
        assertTrue(lg.contains("val scrollLite = liteInScroll || LocalScrollLiteGlass.current"))
        assertTrue("경량 모드에서 backdrop 블러/굴절 건너뜀", lg.contains("if (backdrop != null && !scrollLite)"))
        assertTrue("카드 단위 graphicsLayer 분리", lg.contains("val liteLayer = if (scrollLite) Modifier.graphicsLayer { clip = true } else Modifier"))
        assertTrue("ScrollEdgeFade 스로틀 상수", lg.contains("const val SCROLL_EDGE_BLUR_RECORD_MS = 90L"))
        assertTrue(lg.contains("now - lastRecordAt[0] >= LiquidGlassTokens.SCROLL_EDGE_BLUR_RECORD_MS"))
        assertTrue("그라데이션 정지 배열 remember 캐시", lg.contains("val maskStopsCached = remember(edge)"))

        val settings = mainSrc("ui/SettingsHub.kt")
        assertTrue(settings.contains("CompositionLocalProvider(LocalScrollLiteGlass provides true)"))
        assertTrue(settings.contains("contentType = { \"diag-event\" }"))
        assertTrue(settings.contains("contentType = { \"diag-frame\" }"))
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("LocalBackdropBlurState provides null, LocalScrollLiteGlass provides true"))
        assertTrue(home.contains("contentType = { _, _ -> \"chat-bubble\" }"))
        assertTrue(home.contains("contentType = { _, _ -> \"session\" }"))
        assertTrue(home.contains("contentType = { \"nav\" }"))
        val agent = mainSrc("ui/AgentScreen.kt")
        assertTrue(agent.contains("contentType = { \"agent-card\" }"))
        assertTrue(agent.contains("contentType = { \"model-option\" }"))
        val models = mainSrc("ui/ModelsScreen.kt")
        assertTrue(models.contains("contentType = { \"provider\" }"))
        assertTrue(models.contains("contentType = { \"model-pick\" }"))
    }

    // ─────────── ⑥ 오류/느린 모델 스위치 자동 OFF ───────────

    @Test
    fun modelAutoOffPolicyFor1126() {
        // 401/403/404·키 없음 → 1회 즉시 OFF
        val d404 = ModelAutoOffPolicy.onFailure(0, ErrType.NOT_FOUND)
        assertTrue(d404.off)
        assertEquals("404 지원 안 함", d404.reason)
        assertTrue(ModelAutoOffPolicy.onFailure(0, ErrType.AUTH).off)
        assertTrue(ModelAutoOffPolicy.onFailure(0, ErrType.NO_KEY).off)

        // 일반 오류 연속 3회 → OFF
        val d1 = ModelAutoOffPolicy.onFailure(0, ErrType.SERVER)
        assertFalse(d1.off)
        assertEquals(1, d1.errorStreak)
        val d2 = ModelAutoOffPolicy.onFailure(d1.errorStreak, ErrType.BAD_REQUEST)
        assertFalse(d2.off)
        val d3 = ModelAutoOffPolicy.onFailure(d2.errorStreak, ErrType.EMPTY)
        assertTrue("오류 3회로 자동 OFF", d3.off)
        assertTrue("사유에 3회 포함: ${d3.reason}", d3.reason.contains("3회"))

        // 429/한도는 쿨다운만 — 스위치 OFF 금지 · 연속 카운트 그대로
        val rl = ModelAutoOffPolicy.onFailure(2, ErrType.RATE_LIMIT)
        assertFalse("429 는 스위치 OFF 안 함", rl.off)
        assertEquals(2, rl.errorStreak)
        assertFalse(ModelAutoOffPolicy.onFailure(99, ErrType.DAILY_LIMIT).off)

        // 과도한 지연 — 6000ms 이상 연속 2회 → OFF
        assertFalse(ModelAutoOffPolicy.onSuccess(0, 5_999L).off)
        assertEquals(0, ModelAutoOffPolicy.onSuccess(1, 1_000L).slowStreak)
        val s1 = ModelAutoOffPolicy.onSuccess(0, 6_000L)
        assertFalse(s1.off)
        assertEquals(1, s1.slowStreak)
        val s2 = ModelAutoOffPolicy.onSuccess(s1.slowStreak, 7_500L)
        assertTrue("지연 6초+ 연속 2회 OFF", s2.off)
        assertTrue("사유에 지연 6초+ 포함: ${s2.reason}", s2.reason.contains("지연 6초+"))

        // 최종 사유 칩 문구
        assertEquals("오류 3회로 자동 꺼짐", ModelAutoOffPolicy.chipLabel("오류 3회로 자동 꺼짐"))
        assertEquals("지연 6초+로 자동 꺼짐", ModelAutoOffPolicy.chipLabel("지연 6초+로 자동 꺼짐"))
        assertTrue(ModelAutoOffPolicy.chipLabel("가".repeat(50)).length <= 24)

        // 안전장치 — 마지막 1개 모델은 절대 자동 OFF 하지 않음
        val router = mainSrc("ai/ModelRouter.kt")
        assertTrue(router.contains("if (chain.count { it.enabled } <= 1) {"))
        assertTrue("영구 저장", router.contains("it[idx] = it[idx].copy(enabled = false)"))
        assertTrue("사유 저장", router.contains("s.autoOffReasons = s.autoOffReasons + (item.key to chip)"))
        assertTrue("진단 로그", router.contains("자동 비활성화: \$name (\$chip)"))
        assertTrue("재켜기 초기화", router.contains("fun onModelEnabledByUser(key: String)"))
        assertTrue(router.contains("health.resetModel(key)"))

        val settings = mainSrc("data/Settings.kt")
        assertTrue(settings.contains("var autoOffReasons: Map<String, String>"))
        assertTrue(settings.contains("auto_off_reasons"))
        val reg = mainSrc("ai/ModelHealthRegistry.kt")
        assertTrue(reg.contains("object ModelAutoOffPolicy"))
        assertTrue(reg.contains("const val SLOW_LATENCY_MS = 6_000L"))
        assertTrue(reg.contains("const val ERROR_STREAK_LIMIT = 3"))
        assertTrue(reg.contains("fun resetModel(key: String, now: Long = clock()): Boolean"))
        val ms = mainSrc("ui/ModelsScreen.kt")
        assertTrue(ms.contains("autoOffReason = autoOffReasons[item.key]"))
        assertTrue(ms.contains("ModelAutoOffPolicy.chipLabel(autoOffReason)"))
        assertTrue(ms.contains("if (on) app.router.onModelEnabledByUser(item.key)"))
    }

    // ─────────── ⑦ 버전 · README ───────────

    @Test
    fun versionBumpedTo1126AndReadmeFor1126() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=129"))
        assertTrue(props.contains("versionName=1.0.129"))
        assertEquals("1.0.129", BuildConfig.VERSION_NAME)
        assertEquals(129, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.126"))
        assertTrue("1.0.126 이 1.0.125 위에 있다", readme.indexOf("## NOX 1.0.126") in 0 until readme.indexOf("## NOX 1.0.125"))
        listOf(
            "ocrPoints", "maxElementIndex", "RAW_LIMIT_MAIN", "MAX_TEXT", "stateDescription", "tooltipText", "paneTitle",
            "SUBTLE_BLUR_RADIUS_DP", "FIXED_WIDTH_DP", "splitOverlayStatus", "LocalScrollLiteGlass", "liteInScroll",
            "SCROLL_EDGE_BLUR_RECORD_MS", "ModelAutoOffPolicy", "자동 비활성화", "350ms", "80ms", "700ms", "Version1126Test.kt",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1126Test.kt").isFile)
    }
}
