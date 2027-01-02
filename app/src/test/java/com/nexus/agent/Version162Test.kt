package com.nexus.agent

import com.nexus.agent.agent.AgentAction
import com.nexus.agent.agent.AgentEngine
import com.nexus.agent.agent.NexusAccessibilityService
import com.nexus.agent.agent.PixelChange
import com.nexus.agent.agent.PlanFirst
import com.nexus.agent.agent.Prompt
import com.nexus.agent.agent.TapIndicatorOverlay
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * NOX 1.0.62 —
 * ① Freefall 스타일 빠른 클릭: 일반 탭 제스처 50ms 상수 · 스텝 간 idle 대기 단축(220→120 · 450→250 · 50→30 · quiet 40/60)
 * ② 클릭 통과 투명 오버레이: TYPE_APPLICATION_OVERLAY + FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCHABLE |
 *    FLAG_LAYOUT_IN_SCREEN · Settings.canDrawOverlays 가드 · 500ms 자동 제거 · click/long_click/type/scroll 연결
 * ③ 화면 무변화 시 계속 진행: PlanFirst.verdict 가 다음 단계가 직전과 다른 타겟/동작이면 CONTINUE,
 *    같은 타겟·동작 반복만 REPLAN · 16×16 픽셀 그리드 보조 감지(PixelChange) · 재계획 문구 보강
 * ④ 버전 62
 */
class Version162Test {

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun engineSrc() = src("src/main/java/com/nexus/agent/agent/AgentEngine.kt")
    private fun a11ySrc() = src("src/main/java/com/nexus/agent/agent/NexusAccessibilityService.kt")
    private fun planSrc() = src("src/main/java/com/nexus/agent/agent/PlanFirst.kt")
    private fun overlaySrc() = src("src/main/java/com/nexus/agent/agent/TapIndicatorOverlay.kt")
    private fun pixelSrc() = src("src/main/java/com/nexus/agent/agent/PixelChange.kt")

    private fun action(json: String): AgentAction = Prompt.parseBatch(json).first()

    // ─────────── ① 빠른 클릭 · 대기 단축 ───────────

    @Test fun fastTapDurationAndIdleTuning() {
        assertEquals(20L, NexusAccessibilityService.TAP_DURATION_MS)
        assertEquals(800L, NexusAccessibilityService.LONG_PRESS_DURATION_MS)
        assertEquals(120L, AgentEngine.SCREEN_MID_IDLE_MAX_MS)
        assertEquals(250L, AgentEngine.SCREEN_STEP_IDLE_MAX_MS)
        assertEquals(30L, AgentEngine.SCREEN_IDLE_WAIT_MS)

        val a = a11ySrc()
        // 일반 탭 기본 길이는 50ms 상수, 길게 누르기는 롱프레스 타임아웃보다 긴 800ms 상수
        assertTrue(a.contains("const val TAP_DURATION_MS = 20L"))
        assertTrue(a.contains("suspend fun tap(x: Float, y: Float, durationMs: Long = TAP_DURATION_MS): Boolean"))
        assertTrue(a.contains("suspend fun longPress(x: Float, y: Float): Boolean = tap(x, y, LONG_PRESS_DURATION_MS)"))
        assertFalse(a.contains("durationMs: Long = 30"))
        // 포커스 정착 대기 180/120 → 100/80
        assertTrue(a.contains("delay(if (tapped) 100 else 80)"))

        val e = engineSrc()
        assertTrue(e.contains("const val SCREEN_MID_IDLE_MAX_MS = 120L"))
        assertTrue(e.contains("const val SCREEN_STEP_IDLE_MAX_MS = 250L"))
        assertTrue(e.contains("const val SCREEN_IDLE_WAIT_MS = 30L"))
        assertTrue(e.contains("svc.awaitIdle(minWait, quietMs = 40, maxMs = SCREEN_MID_IDLE_MAX_MS)"))
        assertTrue(e.contains("svc.awaitIdle(minWait, quietMs = 60, maxMs = SCREEN_STEP_IDLE_MAX_MS)"))
        assertFalse(e.contains("quietMs = 70, maxMs = SCREEN_MID_IDLE_MAX_MS"))
        assertFalse(e.contains("quietMs = 110, maxMs = SCREEN_STEP_IDLE_MAX_MS"))
    }

    // ─────────── ② 클릭 통과 투명 오버레이 ───────────

    @Test fun clickThroughOverlayIsNotTouchableAndAutoRemoves() {
        val o = overlaySrc()
        assertTrue(o.contains("const val DURATION_MS = 500L"))
        assertTrue(TapIndicatorOverlay.DURATION_MS in 400L..600L)
        // 다른 앱 위에 표시 + 포커스/터치를 가로채지 않는 플래그
        assertTrue(o.contains("WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE"))
        assertTrue(o.contains("WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN"))
        assertTrue(o.contains("main.postDelayed(removeTask, durationMs.coerceIn(150L, 1500L))"))
        assertTrue(o.contains("wm.removeViewImmediate(v)"))
        // 1.0.121 — 둥근 화살표 유리 커서 + 박스 + 짧은 라벨
        assertTrue("1.0.128 — Glide 공용 렌더러로 커서 그리기", o.contains("renderer.draw(canvas, renderX, renderY, spec)"))
        assertTrue(o.contains("canvas.drawRoundRect(rf, rad, rad, ringPaint)"))
        assertTrue(o.contains("canvas.drawText(text, left + padH, baseY, textPaint)"))

        val a = a11ySrc()
        // 다른 앱 위에 표시 권한이 있을 때만 띄운다
        assertTrue(a.contains("fun showTapIndicator(x: Float, y: Float, label: String, kind: String, bounds: Rect? = null)"))
        assertTrue(a.contains("android.provider.Settings.canDrawOverlays(this)"))
        assertTrue(a.contains("private var tapIndicator: TapIndicatorOverlay? = null"))
        // 캡처·정리 시 즉시 제거해 화면 캡처와 접근성 노드에 방해되지 않게 한다
        assertTrue(a.contains("private suspend fun hideTapIndicatorForCapture()"))
        assertTrue(a.contains("tapIndicator?.detach(); tapIndicator = null"))
        assertTrue(a.contains("hideTapIndicatorForCapture()\n        val gap = SystemClock.uptimeMillis() - lastShotAt"))

        val e = engineSrc()
        val clickPart = e.substring(e.indexOf("\"click\", \"long_click\" -> {"), e.indexOf("\"click\", \"long_click\" -> {") + 2400)
        assertTrue(clickPart.contains("showTapIndicator("))
        assertTrue(clickPart.contains("\"long_click\""))
        val scrollStart = e.indexOf("\"scroll\" -> {")
        val scrollPart = e.substring(scrollStart, scrollStart + 1200)
        assertTrue(scrollPart.contains("showTapIndicator("))
        assertTrue(scrollPart.contains("\"스크롤 \$arrow\""))
        // type 은 smartType 안에서 입력창 위치를 표시한다
        assertTrue(a.contains("showTapIndicator(it.bounds.exactCenterX(), it.bounds.exactCenterY(), it.text.ifBlank { \"입력\" }.take(15), indicatorKind, it.bounds)"))
    }

    // ─────────── ③ 무변화여도 다른 동작이면 계속 진행 ───────────

    @Test fun planFirstContinuesWhenNextStepDiffersAndReplansOnlyOnSameRepeat() {
        val clickSearch = action("""{"action":"click","args":{"text":"검색"}}""")
        val clickSearchAgain = action("""{"action":"click","args":{"label":"검색"}}""")
        val clickOther = action("""{"action":"click","args":{"text":"전송"}}""")
        val clickId3 = action("""{"action":"click","args":{"id":3}}""")
        val clickId4 = action("""{"action":"click","args":{"id":4}}""")
        val typeText = action("""{"action":"type","args":{"text":"이무진"}}""")
        val typeLabel = action("""{"action":"type","args":{"label":"검색어","text":"이무진"}}""")
        val scrollDown = action("""{"action":"scroll","args":{"direction":"down"}}""")
        val scrollUp = action("""{"action":"scroll","args":{"direction":"up"}}""")
        val keyEnter = action("""{"action":"key","args":{"key":"enter"}}""")
        val wait = action("""{"action":"wait","args":{"ms":300}}""")

        // 단계 동일성: 같은 동작 + 같은 타겟(text/label 동일)은 같고, 타겟·동작이 다르면 다른 단계
        assertFalse(PlanFirst.isDifferentStep(clickSearch, clickSearchAgain))
        assertTrue(PlanFirst.isDifferentStep(clickSearch, clickOther))
        assertTrue(PlanFirst.isDifferentStep(clickId3, clickId4))
        assertTrue(PlanFirst.isDifferentStep(clickSearch, typeText))
        assertTrue(PlanFirst.isDifferentStep(clickSearch, scrollDown))
        assertTrue(PlanFirst.isDifferentStep(clickSearch, keyEnter))
        assertTrue(PlanFirst.isDifferentStep(clickSearch, wait))
        assertTrue(PlanFirst.isDifferentStep(clickSearch, typeLabel))
        assertTrue(PlanFirst.isDifferentStep(scrollDown, scrollUp))
        assertFalse(PlanFirst.isDifferentStep(wait, wait))
        assertFalse(PlanFirst.isDifferentStep(null, keyEnter))

        // 무변화 2회 연속이어도 다음 단계가 다른 타겟/동작이면 CONTINUE — REPLAN 으로 끊지 않는다
        val noChange = PlanFirst.StepOutcome(ok = true, noChange = true)
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(noChange, 2, true, clickSearch, clickOther))
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(noChange, 2, true, clickSearch, typeText))
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(noChange, 2, true, clickId3, clickId4))
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(noChange, 2, true, scrollDown, keyEnter))
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(noChange, 2, true, clickSearch, wait))
        // 같은 타겟·같은 동작을 제자리에서 반복하며 무변화면 REPLAN
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(noChange, 2, true, clickSearch, clickSearchAgain))
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(noChange, 2, true, wait, wait))
        // 같은 단계여도 아직 2회가 안 됐으면 계속
        assertEquals(PlanFirst.Verdict.CONTINUE, PlanFirst.verdict(noChange, 1, true, clickSearch, clickSearchAgain))
        // 마지막 단계 뒤에는 확인(CONFIRM), 실패·미발견은 여전히 REPLAN
        assertEquals(PlanFirst.Verdict.CONFIRM, PlanFirst.verdict(PlanFirst.StepOutcome(ok = true), 0, false, clickSearch, null))
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(PlanFirst.StepOutcome(ok = false), 0, true, clickSearch, clickOther))
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(PlanFirst.StepOutcome(ok = true, targetMissing = true), 0, true, clickSearch, clickOther))
        // 기존 3인자 호출(단계 정보 없음)은 예전처럼 무변화 2회 → REPLAN
        assertEquals(PlanFirst.Verdict.REPLAN, PlanFirst.verdict(noChange, 2, true))
    }

    @Test fun replanNoteExplainsSucceededActionMayKeepTreeUnchanged() {
        val clickSearch = action("""{"action":"click","args":{"text":"검색"}}""")
        val typeText = action("""{"action":"type","args":{"text":"이무진"}}""")
        val plain = PlanFirst.replanNote(2, 4, clickSearch, "화면 변화 없음이 2번 이어짐", listOf(typeText))
        assertFalse(plain.contains("직전 동작 실행은 성공했으나"))
        val noted = PlanFirst.replanNote(2, 4, clickSearch, "화면 변화 없음이 2번 이어짐", listOf(typeText), actionSucceeded = true)
        assertTrue(noted.contains("직전 동작 실행은 성공했으나 화면 트리가 그대로일 수 있음"))
        assertTrue(noted.contains("같은 버튼·같은 좌표를 다시 누르지 말고"))
        assertTrue(noted.contains("남은 계획"))
        assertTrue(noted.contains("다음 행동 1개만"))

        val e = engineSrc()
        assertTrue(e.contains("PlanFirst.replanNote(planDone + 1, planTotal, action, why, pendingPlan.drop(1), actionSucceeded = result.ok)"))
        assertTrue(e.contains("PlanFirst.verdict(outcome, planNoChange, pendingPlan.size > 1, action, nextPlanAction)"))
        assertTrue(e.contains("val nextPlanAction = pendingPlan.elementAtOrNull(1)"))
        assertTrue(planSrc().contains("fun isDifferentStep(current: AgentAction?, next: AgentAction?): Boolean"))
        assertTrue(planSrc().contains("if (hasNext && isDifferentStep(current, next)) Verdict.CONTINUE else Verdict.REPLAN"))
    }

    // ─────────── ③-b 16×16 픽셀 변화 보조 감지 ───────────

    private fun solid(w: Int, h: Int, rgb: Int): IntArray = IntArray(w * h) { 0xFF000000.toInt() or rgb }

    @Test fun pixelChangeGridAveragesAndDetectsRealChange() {
        // 왼쪽 절반 검정, 오른쪽 절반 흰색 → 2×2 그리드 셀 평균이 정확히 0 과 255
        val w = 4; val h = 4
        val half = IntArray(w * h) { i -> if ((i % w) < 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        val g2 = PixelChange.gridFromArgb(half, w, h, grid = 2)
        assertEquals(2 * 2 * 3, g2.size)
        assertEquals(0, g2[0]); assertEquals(255, g2[3]) // (0,0)=검정, (0,1)=흰색
        // 단일 색 화면은 모든 셀이 같은 값
        val red = PixelChange.gridFromArgb(solid(16, 16, 0xFF336699.toInt()), 16, 16, grid = 4)
        assertEquals(4 * 4 * 3, red.size)
        for (c in 0 until 16) {
            assertEquals(0x33, red[c * 3]); assertEquals(0x66, red[c * 3 + 1]); assertEquals(0x99, red[c * 3 + 2])
        }

        val base = PixelChange.gridFromArgb(solid(16, 16, 0xFF202020.toInt()), 16, 16)
        // 같은 화면 → 변화 없음
        assertFalse(PixelChange.changed(base, base.copyOf()))
        // 아주 작은 노이즈(1셀만) → 변화 아님
        val oneCell = base.copyOf().apply { this[0] = 255; this[1] = 255; this[2] = 255 }
        assertFalse(PixelChange.changed(base, oneCell))
        // 10% 셀이 크게 바뀜(영상·애니메이션·로딩) → 변화로 인정
        val changedCells = base.copyOf()
        for (c in 0 until 26) { changedCells[c * 3] = (changedCells[c * 3] + 80).coerceAtMost(255); changedCells[c * 3 + 1] += 80; changedCells[c * 3 + 2] += 80 }
        assertTrue(PixelChange.changedRatio(base, changedCells) >= PixelChange.CHANGED_CELL_RATIO)
        assertTrue(PixelChange.changed(base, changedCells))
        // 바뀐 셀 비율은 낮아도 전체가 조금씩 밝아지면 평균 차이로 변화 인정
        val globalShift = IntArray(base.size) { i -> (base[i] + 12).coerceAtMost(255) }
        assertTrue(PixelChange.changedRatio(base, globalShift) < PixelChange.CHANGED_CELL_RATIO)
        assertTrue(PixelChange.meanDelta(base, globalShift) >= PixelChange.MEAN_DELTA)
        assertTrue(PixelChange.changed(base, globalShift))
        // 빈 배열·크기 불일치는 변화 없음으로 안전 처리
        assertFalse(PixelChange.changed(IntArray(0), IntArray(0)))
        assertFalse(PixelChange.changed(base, IntArray(3)))
    }

    @Test fun engineUsesPixelGridAsAuxiliaryChangeCheck() {
        val e = engineSrc()
        assertTrue(e.contains("var shotTaken = false"))
        assertTrue(e.contains("if (shot != null) shotTaken = true"))
        assertTrue(e.contains("val beforePixelGrid = if (shotTaken) svc?.lastShotGridCopy() else null"))
        // 1.0.81 — 트리·포커스·패키지·전체 픽셀·국소 영역 변화를 종합 판정한 changedAfterAction 을 쓴다
        assertTrue(e.contains("var noChange = result.uiAction && after != null && curSnap != null && !changedAfterAction"))
        assertTrue(e.contains("val afterGrid = runCatching { svc.thumbnailGrid() }.getOrNull()"))
        assertTrue(e.contains("val delta = PixelChange.assess(false, false, false, beforePixelGrid, afterGrid)"))
        assertTrue(e.contains("changedNow = true"))
        assertTrue(e.contains("(트리 동일 · 픽셀 변화 감지)"))

        val a = a11ySrc()
        assertTrue(a.contains("const val GRID = 16") || pixelSrc().contains("const val GRID = 16"))
        assertEquals(16, PixelChange.GRID)
        assertTrue(a.contains("var lastShotGrid: IntArray? = null"))
        assertTrue(a.contains("fun lastShotGridCopy(): IntArray? = lastShotGrid?.copyOf()"))
        assertTrue(a.contains("suspend fun thumbnailGrid(): IntArray?"))
        assertTrue(a.contains("private fun gridOf(bmp: Bitmap): IntArray?"))
        assertTrue(a.contains("gridOf(bmp)?.let { lastShotGrid = it }"))
        assertTrue(a.contains("val g = PixelChange.GRID"))
        assertTrue(a.contains("PixelChange.gridFromArgb(px, g, g, g)"))
    }

    // ─────────── ④ 버전 62 ───────────

    @Test fun versionIs162() {
        val root = listOf(File("."), File("..")).first { File(it, "version.properties").isFile }
        val props = File(root, "version.properties").readText()
        assertTrue(props.contains("versionCode=129"))
        assertTrue(props.contains("versionName=1.0.129"))
        val readme = File(root, "README.md").readText()
        assertTrue(readme.contains("## NOX 1.0.62"))
        assertTrue(readme.contains("Version162Test.kt"))
    }
}
