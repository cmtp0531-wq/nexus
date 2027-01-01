package com.nexus.agent

import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.CapturePolicy
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.ScreenReader
import com.nexus.agent.agent.ScreenVerify
import com.nexus.agent.agent.TapCoordinateResolver
import com.nexus.agent.agent.TapIndicatorOverlay
import com.nexus.agent.agent.TaskProgressUi
import com.nexus.agent.agent.TaskQuickAck
import com.nexus.agent.ai.AiRoute
import com.nexus.agent.ai.FileExportIntent
import com.nexus.agent.ai.IntentRouter
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.96 — 🎯 화면 조작 비전/비비전 클릭 정확도·속도 수리 · 좌표 자석 스냅 · 사고 과정 오라우팅 수리
 *
 *  ① TapCoordinateResolver — 0~1000 비율 변환 · 1000 초과 픽셀 좌표 자동 정규화 · 반경 44px 자석 스냅 · 거대 컨테이너(≥35%) 비스냅
 *  ② ScreenModel — @(x,y) 중심 좌표 표기 · 화면 45% 이상 clickable 래퍼 [넓은영역] 표시
 *  ③ CapturePolicy — 일반 앱은 비-비전 초고속 경로 우선 (라벨 없는 아이콘이 85% 미만이면 스크린샷 없음)
 *  ④ clickNode · TapRecovery — ACTION_CLICK ↔ 중심 탭 교차 시도 · tap 에도 showTapIndicator(FLAG_NOT_TOUCHABLE)
 *  ⑤ Set-of-Mark 해상도 — FAST_SHOT_MAX_DIM 1080 · FAST_SHOT_QUALITY 62
 *  ⑥ 의도 라우팅 — "apk파일 불러와줘" 같은 외부 파일 조회·다운로드가 AiRoute.FILE 로 새지 않음 · thoughtFor 간결화
 *  ⑦ 버전 96 / 1.0.96 · README ## NOX 1.0.96
 */
class Version196Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")
    private fun engineSrc(): String = mainSrc("agent/AgentEngine.kt")

    private val report = "내가 안보이게 앱뒤에서 크롬에서 깃허브 열어서 가장 최근에 수정된 프로젝트 apk파일 불러와줘"

    // ─────────── ① TapCoordinateResolver ───────────

    @Test
    fun tapCoordinateConvertsNormalizedToPixels() {
        val r = TapCoordinateResolver.resolve(500, 500, 1600, 2560, emptyList())
        assertEquals(800f, r.px, 0.01f)
        assertEquals(1280f, r.py, 0.01f)
        assertEquals(500, r.nx)
        assertEquals(500, r.ny)
        assertFalse(r.snapped)
        assertNull(r.snappedIndex)
        assertFalse(r.normalizedPixels)
        // 모서리 (0,0) · (1000,1000)
        val topLeft = TapCoordinateResolver.resolve(0, 0, 1600, 2560, emptyList())
        assertEquals(0f, topLeft.px, 0.01f)
        assertEquals(0f, topLeft.py, 0.01f)
        val bottomRight = TapCoordinateResolver.resolve(1000, 1000, 1600, 2560, emptyList())
        assertEquals(1600f, bottomRight.px, 0.01f)
        assertEquals(2560f, bottomRight.py, 0.01f)
    }

    @Test
    fun tapCoordinateNormalizesPixelOverflowAutomatically() {
        // AI 가 0~1000 비율 대신 실제 화면 픽셀(1600x2560)로 답한 경우 → 비율로 역산
        val r = TapCoordinateResolver.resolve(800, 1280, 1600, 2560, emptyList())
        assertTrue(r.normalizedPixels)
        assertEquals(500, r.nx)
        assertEquals(500, r.ny)
        assertEquals(800f, r.px, 0.01f)
        assertEquals(1280f, r.py, 0.01f)
        assertFalse(r.snapped)
        // 한 축만 1000 초과해도 픽셀 좌표로 본다
        val onlyX = TapCoordinateResolver.resolve(1280, 500, 1600, 2560, emptyList())
        assertTrue(onlyX.normalizedPixels)
        assertEquals(800, onlyX.nx)
        assertEquals(1280f, onlyX.px, 0.01f)
        // 화면 밖을 찍은 픽셀 좌표는 0~1000 으로 클램프
        val out = TapCoordinateResolver.resolve(99999, 99999, 1600, 2560, emptyList())
        assertEquals(1000, out.nx)
        assertEquals(1000, out.ny)
    }

    @Test
    fun tapCoordinateSnapsToNearbyButtonCenterWithin44px() {
        // 화면 1000x1000 (비율 == 픽셀). 버튼 (500,500)-(540,540) 중심 (520,520)
        val button = TapCoordinateResolver.Box(3, 500, 500, 540, 540, clickable = true, label = "확인")
        // 중심에서 30px 빗나간 탭 → 버튼 중심으로 스냅
        val r = TapCoordinateResolver.resolve(490, 530, 1000, 1000, listOf(button))
        assertTrue(r.snapped)
        assertEquals(3, r.snappedIndex)
        assertEquals(520f, r.px, 0.01f)
        assertEquals(520f, r.py, 0.01f)
        assertEquals(520, r.nx)
        assertEquals(520, r.ny)
        // 경계: 사각형 안쪽에서 빗나간 거리 0 → 스냅, 바깥 44px 은 스냅, 45px 은 비스냅
        val edgeSnap = TapCoordinateResolver.resolve(456, 520, 1000, 1000, listOf(button))
        assertTrue("경계에서 정확히 44px 은 스냅", edgeSnap.snapped)
        val edgeMiss = TapCoordinateResolver.resolve(455, 520, 1000, 1000, listOf(button))
        assertFalse("45px 은 반경 밖 — 원래 좌표 그대로", edgeMiss.snapped)
        assertEquals(455f, edgeMiss.px, 0.01f)
        assertEquals(520f, edgeMiss.py, 0.01f)
        assertEquals(44f, TapCoordinateResolver.SNAP_RADIUS_PX, 0.01f)
        // 입력칸(editable)도 스냅 대상
        val field = TapCoordinateResolver.Box(5, 100, 700, 900, 780, clickable = false, editable = true, label = "검색어")
        val fr = TapCoordinateResolver.resolve(500, 770, 1000, 1000, listOf(field))
        assertTrue(fr.snapped)
        assertEquals(5, fr.snappedIndex)
        assertEquals(500f, fr.px, 0.01f)
        assertEquals(740f, fr.py, 0.01f)
        // clickable/editable 아닌 박스는 무시
        val text = TapCoordinateResolver.Box(9, 500, 500, 540, 540, clickable = false, editable = false)
        assertFalse(TapCoordinateResolver.resolve(490, 530, 1000, 1000, listOf(text)).snapped)
    }

    @Test
    fun tapCoordinateNeverSnapsToGiantContainer() {
        // 화면 1000x1000. 900x600 = 54% 거대 래퍼(카드·목록 전체) — 스냅 대상에서 제외
        val giant = TapCoordinateResolver.Box(1, 0, 0, 900, 600, clickable = true, label = "목록")
        val r = TapCoordinateResolver.resolve(450, 300, 1000, 1000, listOf(giant))
        assertFalse("화면 35% 이상 거대 컨테이너는 비스냅", r.snapped)
        assertEquals(450f, r.px, 0.01f)
        assertEquals(300f, r.py, 0.01f)
        assertEquals(0.35f, TapCoordinateResolver.MAX_SNAP_AREA_FRACTION, 0.0001f)
        // 거대 래퍼 안의 작은 실제 버튼은 스냅된다
        val inner = TapCoordinateResolver.Box(2, 430, 280, 470, 320, clickable = true, label = "검색")
        val r2 = TapCoordinateResolver.resolve(441, 300, 1000, 1000, listOf(giant, inner))
        assertTrue(r2.snapped)
        assertEquals(2, r2.snappedIndex)
        assertEquals(450f, r2.px, 0.01f)
        assertEquals(300f, r2.py, 0.01f)
        // 정확히 35% 인 박스도 제외 (>=)
        val exact35 = TapCoordinateResolver.Box(4, 0, 0, 500, 700, clickable = true)
        assertFalse(TapCoordinateResolver.resolve(250, 350, 1000, 1000, listOf(exact35)).snapped)
    }

    @Test
    fun tapCoordinatePicksNearestCenterAmongCandidates() {
        val a = TapCoordinateResolver.Box(1, 100, 100, 160, 160, label = "A")   // 중심 (130,130)
        val b = TapCoordinateResolver.Box(2, 190, 100, 250, 160, label = "B")   // 중심 (220,130)
        // (150,130): A 중심까지 20, B 중심까지 70 → A (B 는 경계까지 40 이지만 중심이 더 멀다)
        val r = TapCoordinateResolver.resolve(150, 130, 1000, 1000, listOf(a, b))
        assertTrue(r.snapped)
        assertEquals(1, r.snappedIndex)
        assertEquals(130f, r.px, 0.01f)
        // (205,130): B 안쪽 → B
        val r2 = TapCoordinateResolver.resolve(205, 130, 1000, 1000, listOf(a, b))
        assertTrue(r2.snapped)
        assertEquals(2, r2.snappedIndex)
        assertEquals(220f, r2.px, 0.01f)
    }

    @Test
    fun tapCoordinateSnapWorksWithPixelAnswerOnRealTabletSize() {
        // 1600x2560 화면 · 버튼 (700,2200)-(900,2320) 중심 (800,2260). AI 가 픽셀 (800,2290) 로 답한 경우
        val button = TapCoordinateResolver.Box(7, 700, 2200, 900, 2320, clickable = true, label = "다음")
        val r = TapCoordinateResolver.resolve(800, 2290, 1600, 2560, listOf(button))
        assertTrue(r.normalizedPixels)
        assertTrue(r.snapped)
        assertEquals(7, r.snappedIndex)
        assertEquals(800f, r.px, 0.01f)
        assertEquals(2260f, r.py, 0.01f)
        assertEquals(500, r.nx)
        assertEquals(883, r.ny)   // 2260*1000/2560 = 882.8125 → 반올림 883
    }

    // ─────────── ② ScreenModel @(x,y) · [넓은영역] ───────────

    @Test
    fun screenReaderMarksWideClickableWrapperOver45Percent() {
        assertEquals(45, ScreenReader.WIDE_AREA_PERCENT)
        assertEquals(0.45f, ScreenReader.WIDE_AREA_FRACTION, 0.0001f)
        // 1600x2560 = 4,096,000 · 45% = 1,843,200
        assertFalse("화면의 44% 는 [넓은영역] 아님", ScreenReader.isWideArea(1000, 1800, 1600, 2560))
        assertTrue("화면의 45% 이상은 [넓은영역]", ScreenReader.isWideArea(1000, 1844, 1600, 2560))
        assertTrue("화면 전체를 덮는 래퍼", ScreenReader.isWideArea(1600, 2560, 1600, 2560))
        assertFalse("작은 버튼", ScreenReader.isWideArea(200, 100, 1600, 2560))
        assertFalse("0 크기", ScreenReader.isWideArea(0, 0, 1600, 2560))

        val sm = mainSrc("agent/ScreenModel.kt")
        // 각 줄에 0~1000 정규화 중심 좌표 @(x,y) 표기
        assertTrue(sm.contains("sb.append(\" @(\").append(e.bounds.centerX() * 1000 / screenW.coerceAtLeast(1)).append(',')\n                .append(e.bounds.centerY() * 1000 / screenH.coerceAtLeast(1)).append(')')"))
        // 거대 clickable 래퍼에 [넓은영역] 플래그
        assertTrue(sm.contains("if (e.clickable && isWideArea(e.bounds.width(), e.bounds.height(), screenW, screenH)) flags += \"넓은영역\""))
        assertTrue(sm.contains("@(x,y)=요소 중심 좌표"))
        assertTrue(sm.contains("[넓은영역]=화면 45% 이상을 덮는 큰 클릭 래퍼"))
        // 프롬프트에도 @(x,y) · [넓은영역] 안내
        val prompt = mainSrc("agent/Prompt.kt")
        assertTrue(prompt.contains("@(x,y)는"))
        assertTrue(prompt.contains("[넓은영역]"))
    }

    // ─────────── ③ CapturePolicy 비-비전 우선 ───────────

    @Test
    fun capturePolicyPrefersFastNonVisionPathForNormalApps() {
        assertEquals(3, CapturePolicy.MIN_CLICKABLE_ELEMENTS)
        assertEquals(85, CapturePolicy.UNLABELED_VISION_PERCENT)
        assertEquals(3, CapturePolicy.UNLABELED_MIN_CLICKABLES)

        // 일반 앱: 클릭 요소 8개 중 라벨 없는 아이콘이 4개(50%)라도 비전을 켜지 않는다 (1.0.85 는 50% 에서 켰음)
        assertFalse(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 4))
        assertFalse(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 5))
        assertFalse(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 6))
        // 게임·커스텀 전용: 클릭 8개 중 7개(87.5%) 이상 라벨 없음 → 비전
        assertTrue(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 7))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, unlabeledClickable = 8))
        // 클릭 6개 중 5개(83%)는 미달, 6개 전부(100%)면 비전
        assertFalse(CapturePolicy.shouldCaptureScreenshot(12, 6, false, false, false, unlabeledClickable = 5))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(12, 6, false, false, false, unlabeledClickable = 6))
        // 빈 트리·요소 부족·웹뷰/캔버스·직전 실패/무변화/탭 무변화/강제 비전 → 여전히 스크린샷
        assertTrue(CapturePolicy.shouldCaptureScreenshot(0, 0, false, false, false))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(10, 2, false, false, false))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(30, 12, true, false, false))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(20, 8, false, true, false))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, true))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, lastTapUnchanged = true))
        assertTrue(CapturePolicy.shouldCaptureScreenshot(20, 8, false, false, false, forceVision = true))
        // 일반 앱은 어떤 라벨 없는 요소가 섞여도 비-비전
        assertFalse(CapturePolicy.shouldCaptureScreenshot(40, 15, false, false, false, unlabeledClickable = 10))
        val policy = mainSrc("agent/ActionRouteCache.kt")
        assertTrue(policy.contains("unlabeledClickable * 100 >= clickableElements * UNLABELED_VISION_PERCENT"))
        assertFalse(policy.contains("unlabeledClickable * 2 >= clickableElements"))
        val e = engineSrc()
        assertTrue(e.contains("unlabeledClickable = snap.elements.count { it.clickable && it.text.isBlank() && it.viewId.isBlank() }"))
    }

    // ─────────── ④ clickNode · TapRecovery 교차 시도 · tap 오버레이 ───────────

    @Test
    fun clickNodeFallsBackToActionClickAndTapRecoveryCrossTries() {
        val e = engineSrc()
        val nodeBody = e.substringAfter("private suspend fun clickNode(svc: NexusAccessibilityService, el: UiElement): Boolean")
        val tapAt = nodeBody.indexOf("svc.tap(cx, cy)")
        val clickAt = nodeBody.indexOf("AccessibilityNodeInfo.ACTION_CLICK")
        assertTrue(tapAt >= 0)
        assertTrue("선탭 후 ACTION_CLICK 폴백", clickAt > tapAt)
        assertTrue(nodeBody.contains("return actionClick(el)"))
        assertTrue(e.contains("private fun actionClick(el: UiElement): Boolean"))
        // TapRecovery — ACTION_CLICK 과 중심 탭을 교차 시도
        assertEquals("action_click", ScreenVerify.RECOVERY_ACTION_CLICK)
        val rec = e.substring(e.indexOf("private suspend fun tapRecoveryAfterNoChange("))
        assertTrue(rec.contains("if ((action.name == \"click\" || action.name == \"tap\") && base != null)"))
        assertTrue(rec.contains("tried += ScreenVerify.RECOVERY_ACTION_CLICK"))
        assertTrue(rec.contains("if (actionClick(target))"))
        assertTrue(rec.contains("tried += ScreenVerify.RECOVERY_DIRECT_TAP"))
        val actAt = rec.indexOf("if (actionClick(target))")
        val directAt = rec.indexOf("svc.tap(target.bounds.exactCenterX(), target.bounds.exactCenterY())")
        assertTrue("ACTION_CLICK 뒤 중심 탭 교차", directAt > actAt)
        assertTrue(rec.contains("TapCoordinateResolver.Box("))
    }

    @Test
    fun tapHandlerAppliesSnapAndShowsTouchThroughIndicator() {
        val e = engineSrc()
        val tapPart = e.substring(e.indexOf("\"tap\" -> {"), e.indexOf("\"type\" -> {"))
        assertTrue(tapPart.contains("TapCoordinateResolver.resolve(rawX, rawY, w, h, boxes)"))
        assertTrue(tapPart.contains("val ok = svc.tap(px, py)"))
        assertTrue(tapPart.contains("svc.showTapIndicator("))
        assertTrue("showTapIndicator 는 tap 전에 호출", tapPart.indexOf("svc.showTapIndicator(") < tapPart.indexOf("val ok = svc.tap(px, py)"))
        assertTrue(tapPart.contains("\"tap\","))
        assertTrue(tapPart.contains("요소 중심으로 보정"))

        // TapIndicatorOverlay 는 터치·포커스를 가로채지 않는 플래그
        val o = mainSrc("agent/TapIndicatorOverlay.kt")
        val flags = TapIndicatorOverlay.WINDOW_FLAGS
        assertTrue("FLAG_NOT_FOCUSABLE", (flags and 8) != 0)
        assertTrue("FLAG_NOT_TOUCHABLE", (flags and 16) != 0)
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE"))
        // 서비스 showTapIndicator 는 탭 표시를 tapIndicator 오버레이로 띄운다
        val svc = mainSrc("agent/NexusAccessibilityService.kt")
        assertTrue(svc.contains("fun showTapIndicator(x: Float, y: Float, label: String, kind: String, bounds: Rect? = null)"))
    }

    // ─────────── ⑤ Set-of-Mark 해상도 ───────────

    @Test
    fun fastShotResolutionRaisedTo1080AndQuality62() {
        assertEquals(1080, AgentEngine.FAST_SHOT_MAX_DIM)
        assertEquals(62, AgentEngine.FAST_SHOT_QUALITY)
        val e = engineSrc()
        assertTrue(e.contains("const val FAST_SHOT_MAX_DIM = 1080"))
        assertTrue(e.contains("const val FAST_SHOT_QUALITY = 62"))
        assertTrue(e.contains("screenshotJpegB64(FAST_SHOT_MAX_DIM, FAST_SHOT_QUALITY"))
    }

    // ─────────── ⑥ 의도 라우팅 오분류 회귀 ───────────

    @Test
    fun externalApkFetchIsNotRoutedToFileExport() {
        // 제보 문장: "내가 안보이게 앱뒤에서 크롬에서 깃허브 열어서 가장 최근에 수정된 프로젝트 apk파일 불러와줘"
        assertNull("실제 PDF·문서 생성 요청이 아니다", FileExportIntent.detect(report))
        assertTrue(IntentRouter.isExternalFileFetch(report))
        // FILE 로 분류됐더라도 refineRoute 가 DEVICE(도구 루프)로 돌린다
        assertEquals(AiRoute.DEVICE, IntentRouter.refineRoute(AiRoute.FILE, report))
        assertTrue(IntentRouter.fallbackRoute(report) != AiRoute.FILE)
        // 다른 경로는 그대로
        assertEquals(AiRoute.SEARCH, IntentRouter.refineRoute(AiRoute.SEARCH, report))
        assertEquals(AiRoute.CHAT, IntentRouter.refineRoute(AiRoute.CHAT, "안녕"))
        // 파일 생성 계획이 있으면 FILE 유지
        assertNotNull(FileExportIntent.detect("11장 pdf 만들어줘"))
        assertEquals(AiRoute.FILE, IntentRouter.refineRoute(AiRoute.FILE, "11장 pdf 만들어줘"))
        assertEquals(AiRoute.FILE, IntentRouter.refineRoute(AiRoute.FILE, "이거 pdf로 만들어줘"))
        assertFalse(IntentRouter.isExternalFileFetch("11장 pdf 만들어줘"))
        // 파일 생성도 외부 조회도 아닌 데 FILE 이면 대화로
        assertEquals(AiRoute.CHAT, IntentRouter.refineRoute(AiRoute.FILE, "그거 정리해줘"))

        // 백그라운드 웹·GitHub 정책: 이 문장은 둘 다 해당된다
        assertTrue(com.nexus.agent.agent.BackgroundWebPolicy.isBackgroundRequest(report))
        assertTrue(com.nexus.agent.github.GitHubPolicy.isGitHubWork(report))

        // AgentEngine 배선 — FILE/CHAT 으로 새지 않고 도구 루프(backgroundWeb)로 보낸다
        val e = engineSrc()
        assertTrue(e.contains("val bgTools = GitHubPolicy.isGitHubWork(goal) || BackgroundWebPolicy.isBackgroundRequest(goal)"))
        assertTrue(e.contains("bgTools && (route0 == AiRoute.FILE || route0 == AiRoute.CHAT) -> AiRoute.DEVICE"))
        assertTrue(e.contains("else -> IntentRouter.refineRoute(route0, goal, pendingWork)"))
        assertTrue(e.contains("else if (bgTools) {"))
        assertTrue(e.contains("runDevice(goal, ctx, app.settings.maxSteps, backgroundWeb = true)"))
        assertTrue(e.contains("backgroundWeb = bgTools || BackgroundWebPolicy.shouldUseBackground(goal)"))
        // 라우터 프롬프트에 기존 파일 불러오기·다운로드는 FILE 아님 명시
        val sys = IntentRouter.systemPrompt()
        assertTrue(sys.contains("NEVER FILE"))
        assertTrue(sys.contains("불러와줘"))
        assertTrue(sys.contains("apk파일"))
    }

    @Test
    fun thoughtForIsConciseAndNeverRepeatsUserSentence() {
        val t = IntentRouter.thoughtFor(AiRoute.FILE, report)
        assertTrue(t.startsWith("요청 파악 · "))
        assertTrue(t.endsWith("→ 파일 생성"))
        assertFalse("사용자 말을 따옴표로 반복하지 않는다", t.contains("사용자 말("))
        assertFalse(t.contains("내가 안보이게"))
        assertFalse(t.contains("apk파일"))
        assertFalse(t.contains("직전 대화를 함께 읽고"))
        assertTrue(t.length <= 90)
        // 다른 경로도 같은 형식
        val remote = IntentRouter.thoughtFor(AiRoute.REMOTE, "휴대폰 잠금해제 해줘")
        assertTrue(remote.startsWith("요청 파악 · "))
        assertTrue(remote.contains("원격"))
        assertFalse(remote.contains("휴대폰 잠금해제"))

        val src = mainSrc("ai/IntentRouter.kt")
        assertTrue(src.contains("return \"요청 파악 · \$what → \${route.label}\""))
        assertFalse(src.contains("사용자 말(\\\"\$g\\\")과 직전 대화를 함께 읽고 판단"))

        // AgentEngine 의 중복·장황한 라우팅 로그 제거
        val e = engineSrc()
        assertFalse(e.contains("사용자 말과 직전 대화를 함께 읽고 어떤 경로로 처리할지 판단하는 중…"))
        assertFalse(e.contains("직전 대화 \${recent.size}턴을 맥락으로 함께 읽는 중…"))
        assertTrue(e.contains("thought = \"요청 파악 중…\""))
        assertTrue(e.contains("think(IntentRouter.thoughtFor(route, goal))"))
    }

    // ─────────── ⑦-2 작업 속보: TaskQuickAck · 진행 카드 · 공유 버튼 · download_file ───────────

    @Test
    fun taskQuickAckReflectsPersonalityForWorkRequestsOnly() {
        // 말투·성격 지침이 시스템 프롬프트에 반드시 들어간다
        val personality = "편하게 반말로, 말이 적고 시크하게 말해. 줄임말 가끔 써."
        val sys = TaskQuickAck.buildSystemPrompt("녹스", personality)
        assertNotNull(sys)
        assertTrue("성격·말투 지침 포함", sys!!.contains(personality))
        assertTrue(sys.contains("알았어. 3D 씬 만들고 영상 녹화해 줄게."))
        assertFalse("1.0.118 금지어 제거(무작위)", sys.contains("무작위"))
        // 말투 지침이 비어 있으면 띄우지 않는다 (성격 미반영 고정 문구 금지)
        assertNull(TaskQuickAck.buildSystemPrompt("녹스", ""))
        assertNull(TaskQuickAck.buildSystemPrompt("녹스", "   "))

        // 랜덤 고정 문구 금지 · 900ms 타임아웃 · 작업형 요청 전용
        assertTrue(TaskQuickAck.ENABLED)
        assertFalse(TaskQuickAck.USES_RANDOM_TEMPLATE)
        assertEquals(3_000L, TaskQuickAck.TIMEOUT_MS)
        assertTrue(TaskQuickAck.shouldAck("3D 씬 만들고 WebM 영상으로 녹화해서 저장해줘"))
        assertFalse(TaskQuickAck.shouldAck(""))
        assertFalse(TaskQuickAck.shouldAck("ㅇ"))

        // sanitize — 첫 줄만 · 머리말·따옴표 제거 · URL· 코드·긴 문장 거부
        assertEquals("알았어. 3D 씬 만들고 영상 녹화해 줄게.", TaskQuickAck.sanitize("녹스: \"알았어. 3D 씬 만들고 영상 녹화해 줄게.\""))
        assertNull(TaskQuickAck.sanitize("http://example.com 은 못 가"))
        val varied200 = (0 until 200).joinToString("") { ('가' + it).toString() }
        assertEquals(varied200, TaskQuickAck.sanitize(varied200))
        assertNull(TaskQuickAck.sanitize("  "))

        // AgentEngine 배선: 작업형 경로 시작 시 launchTaskQuickAck · personalityInstruction() 사용 · TaskDomain.FAST · 900ms
        val e = engineSrc()
        assertTrue(e.contains("private fun launchTaskQuickAck(goal: String)"))
        assertTrue(e.contains("TaskQuickAck.buildSystemPrompt(app.settings.agentNameOr(), app.settings.personalityInstruction())"))
        assertTrue(e.contains("domain = TaskDomain.FAST"))
        assertTrue(e.contains("attemptTimeoutMs = TaskQuickAck.TIMEOUT_MS"))
        assertTrue(e.contains("withTimeoutOrNull(TaskQuickAck.TIMEOUT_MS)"))
        assertTrue(e.contains("ChatItem(Role.NEXUS, ack, model = TaskQuickAck.MODEL_LABEL, quickAck = true)"))
        // coding · fileExport · writing · search(deep/explicit/auto) · deepThink · runDevice · runAiRoute(작업형)
        assertTrue(e.split("launchTaskQuickAck(goal)").size - 1 >= 8)
        assertTrue("1.0.115 — 통합 FAST 디스패처가 quick_ack 을 한 번에 띄운다", e.contains("showDispatchQuickAck(decision, goal)"))
    }

    @Test
    fun taskProgressCardShowsFriendlyTitleElapsedTimerAndCurrentAction() {
        // 경과 시간 포맷 — 0:12 지남 · 10:01 지남
        assertEquals("0:12 지남", TaskProgressUi.elapsedLabel(1_000L, 13_000L))
        assertEquals("10:01 지남", TaskProgressUi.elapsedLabel(1_000L, 1_000L + 601_000L))
        assertEquals("0:00 지남", TaskProgressUi.elapsedLabel(5_000L, 5_400L))
        assertEquals("0:05 지남", TaskProgressUi.elapsedLabel(5_000L, 10_000L))
        assertEquals("", TaskProgressUi.elapsedLabel(0L, 10_000L))
        assertEquals("0:00 지남", TaskProgressUi.elapsedLabel(10_000L, 9_000L))  // 시계 오차도 음수 없이

        // 작업 제목 — 35자 이내 사용자 친화 작업명 (내부 설계 장문 아님)
        assertEquals("GitHub 최신 APK 확인", TaskProgressUi.taskTitle("내가 안보이게 앱뒤에서 크롬에서 깃허브 열어서 가장 최근에 수정된 프로젝트 apk파일 불러와줘", ""))
        val title3d = TaskProgressUi.taskTitle("3D 씬 만들고 WebM 영상으로 녹화해서 저장해줘", "")
        assertEquals("3D 씬 만들고 WebM 영상으로 녹화해서 저장해줘", title3d)
        val longTitle = TaskProgressUi.taskTitle("가".repeat(80), "")
        assertTrue(longTitle.length <= TaskProgressUi.TITLE_MAX_CHARS)
        assertTrue(longTitle.endsWith("…"))
        assertEquals(TaskProgressUi.DEFAULT_TITLE, TaskProgressUi.taskTitle("", ""))
        assertTrue("화면 조작", TaskProgressUi.taskTitle("", "", "화면 조작") == "화면 조작")

        // 현재 행동 한 줄 — "'편집' 클릭 중…" · "웹페이지 확인 중…"
        assertEquals("'편집' 클릭 중…", TaskProgressUi.actionStatus("click", JSONObject().put("text", "편집")))
        assertEquals("화면 항목 클릭 중…", TaskProgressUi.actionStatus("click"))
        assertEquals("웹페이지 확인 중…", TaskProgressUi.actionStatus("fetch_page"))
        assertEquals("'유튜브' 여는 중…", TaskProgressUi.actionStatus("open_app", JSONObject().put("name", "유튜브")))
        assertEquals("웹 검색 중…", TaskProgressUi.actionStatus("search_web"))
        assertEquals("파일 내려받는 중…", TaskProgressUi.actionStatus("download_file"))
        assertEquals("GitHub 확인 중…", TaskProgressUi.actionStatus("gh_tree"))
        // 단계 번호를 떼고 "…중…" 을 정리한다
        assertEquals("아키텍처 설계 중…", TaskProgressUi.currentAction("1. 아키텍처 설계 중…", true))
        assertEquals("코드 작성 중…", TaskProgressUi.currentAction("2. 코드 작성 중…", true))
        assertEquals("다음 동작 준비 중…", TaskProgressUi.currentAction("", true))
        assertEquals("", TaskProgressUi.currentAction("", false))

        // HomeScreen 진행 카드 — LaunchedEffect 1초 타이머 · elapsedLabel · taskTitle · currentAction · coding 상태 줄
        val home = mainSrc("ui/HomeScreen.kt")
        assertTrue(home.contains("TaskProgressUi.elapsedLabel(state.startedAt, elapsedNow)"))
        assertTrue(home.contains("LaunchedEffect(state.running, state.startedAt)"))
        assertTrue(home.contains("delay(1000L)"))
        assertTrue(home.contains("TaskProgressUi.taskTitle(state.goal, state.requestSummary)"))
        assertTrue(home.contains("TaskProgressUi.currentAction(state.status, true)"))
        assertTrue(home.contains("TaskProgressUi.currentAction(state.status, state.running)"))
        assertTrue(home.contains("Text(elapsedText, color = NexusColors.Mist"))
        // 코딩 카드에서도 상태 줄 표시 (전에는 codingSteps 만 그렸음)
        val card = home.substring(home.indexOf("private fun TaskProgressCard("), home.indexOf("private fun DeepStepRow("))
        assertTrue(card.contains("else if (coding)"))
        assertTrue(card.contains("TaskProgressUi.currentAction(state.status, true)"))

        // AgentEngine — 행동 전에 지금 하는 행동을 status 로 갱신 · taskTitle 설정
        val e = engineSrc()
        assertTrue(e.contains("set { it.copy(status = TaskProgressUi.actionStatus(action.name, action.args)) }"))
        assertTrue(e.contains("val taskTitle: String = \"\""))
        assertTrue(e.contains("taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, \"코딩 작업\")"))
        assertTrue(e.contains("taskTitle = TaskProgressUi.taskTitle(goal, _state.value.requestSummary, \"화면 조작\")"))
    }

    @Test
    fun generatedFileCardHasShareButtonAndDownloadAttachToolsWired() {
        val home = mainSrc("ui/HomeScreen.kt")
        val cardStart = home.indexOf("private fun GeneratedFileCard(")
        val card = home.substring(cardStart, home.indexOf("/** AI 답변 아래 작고 흐린 미니 액션", cardStart))
        // 버튼 순서: 다운로드 → 열기 → 공유 → 보관함에 저장
        val dl = card.indexOf("CardAction(if (savedToDownloads)")
        val open = card.indexOf("CardAction(\"열기\"")
        val share = card.indexOf("CardAction(\"공유\"")
        val lib = card.indexOf("CardAction(\"보관함에 저장\"")
        assertTrue("다운로드 버튼", dl >= 0)
        assertTrue("열기 버튼", open > dl)
        assertTrue("공유 버튼이 열기와 보관함 사이에 있어야 한다", share > open && share < lib)
        assertTrue(card.contains("glyph = Glyph.SHARE"))
        assertTrue(card.contains("VideoEditor.shareFile(context, shareFile, att.mime.ifBlank { \"*/*\" })"))
        assertTrue("공유 버튼은 FileProvider 기반 Android 공유 시트를 호출한다", card.contains("shareFile"))
        assertTrue(home.contains("import com.nexus.agent.agent.VideoEditor"))

        // DeviceTools — 외부 URL 다운로드 · 로컬 파일 첨부
        val dt = mainSrc("agent/DeviceTools.kt")
        assertTrue(dt.contains("fun downloadUrlToOutbox(ctx: Context, url: String, name: String = \"\", token: String = \"\"): OutboxResult"))
        assertTrue(dt.contains("fun attachFileToOutbox(ctx: Context, pathIn: String): OutboxResult"))
        assertTrue(dt.contains("setRequestProperty(\"Authorization\", \"Bearer \$token\")"))
        assertTrue(dt.contains("private fun isGitHubHost(url: String): Boolean"))
        assertTrue(dt.contains("instanceFollowRedirects = false"))
        assertTrue(dt.contains("autoDownloadToPublic(ctx, GeneratedFileAttachment.create(f.name, mime, f.length(), f.absolutePath))"))

        // AgentEngine 핸들러 — file=attachment 로 채팅 다운로드·공유 카드가 뜨게 한다 · githubToken() 자동 첨부
        val e = engineSrc()
        assertTrue(e.contains("\"download_file\" -> {"))
        assertTrue(e.contains("\"attach_file\" -> {"))
        assertTrue(e.contains("DeviceTools.downloadUrlToOutbox(app, url, strArg(\"name\", \"filename\", \"file\"), githubToken())"))
        assertTrue(e.contains("DeviceTools.attachFileToOutbox(app, path)"))
        assertTrue(e.contains("ExecResult(r.ok, r.message, file = r.attachment)"))

        // Prompt — 행동 목록과 "불러와줘 → download_file" 안내
        assertTrue(Prompt.SYSTEM.contains("download_file{\"url\",\"name\"}"))
        assertTrue(Prompt.SYSTEM.contains("attach_file{\"path\"}"))
        assertTrue(Prompt.SYSTEM.contains("download_file{\"url\",\"name\"} 로 내려받아 채팅 다운로드·공유 카드로 바로 전달"))
        assertTrue(Prompt.COMPACT_DEVICE_SYSTEM.contains("download_file{\"url\",\"name\"}"))
        // GemStore 권한 매핑
        assertTrue(mainSrc("data/GemStore.kt").contains("\"save_file\", \"save_docx\", \"save_pdf\", \"open_file\", \"download_file\", \"attach_file\""))
    }

    // ─────────── ⑧ 버전 96 · README ───────────

    @Test
    fun versionBumpedTo196AndReadmeUpdated() {
        val props = rootFile("version.properties").readText()
        val code = Regex("versionCode=(\\d+)").find(props)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        assertEquals(118, code)
        assertTrue(props.contains("versionName=1.0.118"))
        val readme = rootFile("README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.96"))
        assertTrue(readme.contains("Version196Test.kt"))
        assertTrue(readme.contains("TapCoordinateResolver"))
        assertTrue(readme.contains("[넓은영역]"))
        assertTrue(readme.contains("refineRoute"))
        assertTrue(readme.contains("TaskQuickAck"))
        assertTrue(readme.contains("TaskProgressUi"))
        assertTrue(readme.contains("download_file"))
        assertTrue(readme.contains("shareFile"))
        assertTrue("1.0.96 이 1.0.95 위에 있다", readme.indexOf("## NOX 1.0.96") in 0 until readme.indexOf("## NOX 1.0.95"))
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version196Test.kt").isFile)
        assertEquals(118, BuildConfig.VERSION_CODE)
        assertEquals("1.0.118", BuildConfig.VERSION_NAME)
    }
}
