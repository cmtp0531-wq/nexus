package com.nexus.agent

import com.nexus.agent.agent.ActionRouteCache
import com.nexus.agent.agent.FrameDiff
import com.nexus.agent.agent.NormalizedRect
import com.nexus.agent.agent.OcrLine
import com.nexus.agent.agent.Rgb
import com.nexus.agent.agent.ScreenChangeStore
import com.nexus.agent.agent.TaskStatusGlassPill
import com.nexus.agent.agent.ViewIdMatcher
import android.view.WindowManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * NOX 1.0.127 — 모델 캐시 실패 무한 루프 박멸 + viewId 문자열 id 자동 매칭 + 모든 앱 버튼 누락 수리 + 변화 프레임 보관 120건 확대
 *
 *  ① ActionRouteCache — 실패 즉시 폐기(invalidate) · 다음 스텝 forceFreshModel · MAX_CONSECUTIVE_CACHE_FAIL=1 ·
 *      같은 실패 시그니처 재시도 금지 · 금고 자리표시자({{VAULT:...}}) type/paste_text 캐시 금지 · 실패 실행 저장 금지
 *  ② ViewIdMatcher / elementAtByIdOrViewId — "key1" · "id:key1" · 대소문자 무시 · 포함 일치(단일/클릭 가능 우선) ·
 *      정확한 notFoundMessage
 *  ③ ScreenModel — isVisibleToUser=false 여도 자식 재귀(walk) · ACTION_CLICK/ACTION_LONG_CLICK 인식 · TYPE_SYSTEM 필터 완화
 *  ④ ScreenChangeStore — MAX_FRAMES 120 · MAX_THUMBNAIL_FRAMES 60(오래된 프레임은 썸네일만 비움) · toPromptSummary 600자 유지 ·
 *      DiagnosticLogScreen "보관 120건(썸네일 최근 60건)" 안내
 *  ⑤ 하단 유리구슬 미표시 긴급 수리 — FLAG_BLUR_BEHIND/blurBehindRadius 예외 시 무블러 폴백 재시도 ·
 *      hiddenDepth 고착 방지(작업 시작·attach 시 보정 + showWin) · 실패 시 attached=false 유지·DiagnosticLog 1회 기록
 *  ⑥ 버전 1.0.127 · README
 */
class Version1127Test {

    @Before
    fun setUp() {
        ScreenChangeStore.clear()
        ScreenChangeStore.recordUnchangedFrames = ScreenChangeStore.DEFAULT_RECORD_UNCHANGED
    }

    @After
    fun tearDown() {
        ScreenChangeStore.clear()
        ScreenChangeStore.recordUnchangedFrames = ScreenChangeStore.DEFAULT_RECORD_UNCHANGED
    }

    private fun rootFile(rel: String): File = File(rel).let { if (it.exists()) it else File("../$rel") }
    private fun src(rel: String): String = rootFile(rel).readText()
    private fun mainSrc(rel: String): String = src("src/main/java/com/nexus/agent/$rel")

    // ─────────── ① ActionRouteCache 실패 즉시 폐기 · 금고 캐시 금지 ───────────

    @Test
    fun actionRouteCacheFailureKilledImmediatelyFor1127() {
        assertEquals(1, ActionRouteCache.MAX_CONSECUTIVE_CACHE_FAIL)
        assertTrue(ActionRouteCache.CACHE_FAIL_WARNING.isNotBlank())

        // 캐시 put → get → 실패 시 즉시 invalidate → 다시 get 하면 null
        val cache = ActionRouteCache()
        val key = ActionRouteCache.key("유튜브에서 노래 틀어줘", "com.google.android.youtube", "12345")
        val route = ActionRouteCache.CachedRoute(listOf("click" to "{\"id\":\"key1\"}"), thought = "검색 버튼")
        cache.put(key, route)
        assertNotNull(cache.get(key))
        assertEquals(1, cache.size())
        cache.invalidate(key)
        assertNull("실패한 캐시 엔트리는 즉시 폐기되어야 한다", cache.get(key))
        assertEquals(0, cache.size())

        // 금고 자리표시자({{VAULT:...}})가 든 type/paste_text/set_text 는 캐시 금지
        assertTrue(ActionRouteCache.hasVaultPlaceholder("{{VAULT:google:PASSWORD}}"))
        assertTrue(ActionRouteCache.isVaultAction("type", "{\"text\":\"{{VAULT:google:PASSWORD}}\",\"submit\":true}"))
        assertTrue(ActionRouteCache.isVaultAction("paste_text", "{\"text\":\"{{vault:naver:PASSWORD}}\"}"))
        assertTrue(ActionRouteCache.isVaultAction("set_text", "{{VAULT:google:USERNAME}}"))
        assertFalse("일반 입력은 금고 액션이 아님", ActionRouteCache.isVaultAction("type", "{\"text\":\"안녕\"}"))
        assertFalse("click 은 금고 액션 아님", ActionRouteCache.isVaultAction("click", "{\"id\":\"key1\"}"))
        assertFalse(ActionRouteCache.isActionCacheable("type", "{\"text\":\"{{VAULT:google:PASSWORD}}\"}"))
        assertTrue(ActionRouteCache.isActionCacheable("type", "{\"text\":\"날씨\"}"))
        val vaultBatch = listOf(
            "click" to "{\"id\":\"3\"}",
            "type" to "{\"text\":\"{{VAULT:google:PASSWORD}}\",\"submit\":true}",
        )
        assertFalse("금고 자리표시자가 든 배치는 통째로 캐시 금지", ActionRouteCache.isRouteCacheable(vaultBatch))
        assertTrue(ActionRouteCache.isRouteCacheable(listOf("click" to "{\"id\":\"3\"}", "type" to "{\"text\":\"날씨\"}")))

        // 비숫자 viewId id 가 현재 화면에 없으면 캐시 즉시 폐기 대상
        assertTrue(
            "화면 viewId 에 없는 'key1' → 폐기",
            ActionRouteCache.staleOnScreen(listOf("click" to "{\"id\":\"key1\"}"), listOf("btn_search", "btn_more")),
        )
        assertFalse(
            "화면에 key1 이 있으면 유효",
            ActionRouteCache.staleOnScreen(listOf("click" to "{\"id\":\"key1\"}"), listOf("key1", "btn_search")),
        )
        assertFalse(
            "'id:key1' 접두사도 key1 로 인식",
            ActionRouteCache.staleOnScreen(listOf("click" to "{\"id\":\"id:key1\"}"), listOf("key1")),
        )
        assertTrue(
            "type 도 viewId 문자열 id 검사",
            ActionRouteCache.staleOnScreen(listOf("type" to "{\"id\":\"edit_user\",\"text\":\"abc\"}"), listOf("key1")),
        )
        assertFalse(
            "숫자 id 는 화면 번호 로직에 맡기고 stale 로 보지 않음",
            ActionRouteCache.staleOnScreen(listOf("click" to "{\"id\":\"3\"}"), emptyList()),
        )
        assertTrue(
            "금고 액션은 캐시 참조 자체가 stale",
            ActionRouteCache.staleOnScreen(listOf("type" to "{\"text\":\"{{VAULT:google:PASSWORD}}\"}"), listOf("key1")),
        )
        assertEquals("key1", ActionRouteCache.rawIdOf("{\"id\":\"key1\"}"))
        assertEquals("7", ActionRouteCache.rawIdOf("{\"index\":7}"))

        // 소스 불변식 — 실패 즉시 폐기 · forceFreshModel · failedCacheKeys · 연속 실패 상한 · 금고/실패 저장 금지
        val cacheSrc = mainSrc("agent/ActionRouteCache.kt")
        assertTrue(cacheSrc.contains("const val MAX_CONSECUTIVE_CACHE_FAIL = 1"))
        assertTrue(cacheSrc.contains("fun staleOnScreen(actions: List<Pair<String, String>>, viewIds: List<String>): Boolean"))
        assertTrue(cacheSrc.contains("fun isRouteCacheable(actions: List<Pair<String, String>>): Boolean"))
        assertTrue(cacheSrc.contains("fun isVaultAction(name: String, argsText: String): Boolean"))
        assertTrue(cacheSrc.contains("fun hasVaultPlaceholder(text: String): Boolean"))

        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("var forceFreshModel = false"))
        assertTrue(e.contains("var cacheFailStreak = 0"))
        assertTrue(e.contains("val failedCacheKeys = mutableSetOf<String>()"))
        assertTrue(e.contains("var batchOk = true"))
        assertTrue(e.contains("if (!result.ok) batchOk = false"))
        assertTrue(e.contains("ActionRouteCache.MAX_CONSECUTIVE_CACHE_FAIL"))
        assertTrue(e.contains("forceFreshModel = true"))
        assertTrue(e.contains("failedCacheKeys += cacheKey"))
        assertTrue(e.contains("cacheFailStreak++"))
        assertTrue(e.contains("ActionRouteCache.CACHE_FAIL_WARNING"))
        assertTrue(e.contains("ActionRouteCache.staleOnScreen("))
        assertTrue(e.contains("ActionRouteCache.isRouteCacheable("))
        assertTrue(e.contains("ActionRouteCache.isActionCacheable(action.name, action.args.toString())"))
        assertTrue("캐시 폐기가 최소 2곳(UI 검증 뒤 · 비UI 실패)에서 일어난다", Regex("app\\.actionCache\\.invalidate\\(cacheKey\\)").findAll(e).count() >= 2)
        assertTrue("실패한 실행은 캐시에 저장하지 않는다", e.contains("if (!fromPlan && !cachedRun && batchOk && cacheKey != null && cacheKey !in failedCacheKeys && executed > 0)"))
        assertTrue("캐시 건너뛰고 모델로 넘어가는 스텝에서 강제 플래그 해제", e.contains("if (!cachedRun) forceFreshModel = false"))
    }

    // ─────────── ② viewId 문자열 id 자동 매칭 ───────────

    @Test
    fun viewIdStringIdMatchingFor1127() {
        // 정규화 — "id:key1" / "ID:key1" 접두사 제거 · 숫자 번호는 viewId 질의가 아님
        assertEquals("key1", ViewIdMatcher.normalizeQuery("key1"))
        assertEquals("key1", ViewIdMatcher.normalizeQuery("id:key1"))
        assertEquals("Key1", ViewIdMatcher.normalizeQuery(" id:Key1 "))
        assertEquals("Key1", ViewIdMatcher.normalizeQuery("ID:Key1"))
        assertNull(ViewIdMatcher.normalizeQuery("3"))
        assertNull(ViewIdMatcher.normalizeQuery(""))
        assertNull(ViewIdMatcher.normalizeQuery("null"))
        assertTrue(ViewIdMatcher.isViewIdQuery("key1"))
        assertTrue(ViewIdMatcher.isViewIdQuery("id:key1"))
        assertFalse(ViewIdMatcher.isViewIdQuery("3"))
        assertFalse(ViewIdMatcher.isViewIdQuery(""))

        val refs = listOf(
            ViewIdMatcher.Ref(1, "btn_search", true),
            ViewIdMatcher.Ref(2, "key1", true),
            ViewIdMatcher.Ref(3, "key1_backup", false),
            ViewIdMatcher.Ref(4, "pre_key1", false),
            ViewIdMatcher.Ref(5, "other", true),
        )
        // 숫자면 1-based index 정확 일치
        assertEquals(1, ViewIdMatcher.resolveIndex("1", refs))
        assertEquals(5, ViewIdMatcher.resolveIndex("5", refs))
        assertNull("범위 밖 숫자", ViewIdMatcher.resolveIndex("9", refs))
        assertNull("0 번 없음", ViewIdMatcher.resolveIndex("0", refs))
        // viewId 대소문자 무시 정확 일치 (포함 일치보다 우선)
        assertEquals(2, ViewIdMatcher.resolveIndex("key1", refs))
        assertEquals(2, ViewIdMatcher.resolveIndex("id:key1", refs))
        assertEquals(2, ViewIdMatcher.resolveIndex("KEY1", refs))
        assertEquals(1, ViewIdMatcher.resolveIndex("btn_search", refs))
        assertNull("없는 viewId", ViewIdMatcher.resolveIndex("nope", refs))

        // 포함 일치 — 단일이면 채택
        val single = listOf(ViewIdMatcher.Ref(1, "btn_search_long", false), ViewIdMatcher.Ref(2, "other", false))
        assertEquals(1, ViewIdMatcher.resolveIndex("search", single))
        // 여러 개면 클릭 가능 우선
        val multi = listOf(
            ViewIdMatcher.Ref(1, "btn_item_x", false),
            ViewIdMatcher.Ref(2, "btn_item_y", true),
            ViewIdMatcher.Ref(3, "btn_item_z", false),
        )
        assertEquals(2, ViewIdMatcher.resolveIndex("item", multi))
        // 모두 비클릭 + 여러 개면 모호하므로 누르지 않는다
        val ambiguous = listOf(ViewIdMatcher.Ref(1, "btn_item_x", false), ViewIdMatcher.Ref(2, "btn_item_y", false))
        assertNull(ViewIdMatcher.resolveIndex("item", ambiguous))

        // 정확한 오류 안내
        assertEquals(
            "요소 'key1'을(를) 현재 화면에서 찾지 못함 — 목록의 숫자 [번호] 또는 text 글자를 사용하라",
            ViewIdMatcher.notFoundMessage("key1"),
        )
        assertEquals(
            "요소 'key1'을(를) 현재 화면에서 찾지 못함 — 목록의 숫자 [번호] 또는 text 글자를 사용하라",
            ViewIdMatcher.notFoundMessage("id:key1"),
        )

        val e = mainSrc("agent/AgentEngine.kt")
        assertTrue(e.contains("private fun elementAtByIdOrViewId(snap: ScreenSnapshot?, rawId: String?): UiElement?"))
        assertTrue(e.contains("val refs = snap.elements.map { ViewIdMatcher.Ref(it.index, it.viewId, it.clickable || it.editable) }"))
        assertTrue(e.contains("val idx = ViewIdMatcher.resolveIndex(rawId, refs) ?: return null"))
        assertTrue(e.contains("ViewIdMatcher.isViewIdQuery(rawId)"))
        assertTrue(e.contains("ViewIdMatcher.notFoundMessage(rawId)"))
        assertTrue("click/long_click 이 viewId 매칭 사용", e.contains("elementAtByIdOrViewId(snap, rawId)"))
        assertTrue("무변화 재시도도 viewId 매칭 사용", e.contains("elementAtByIdOrViewId(base, rawId)"))
        assertTrue("매칭 호출이 click·type·paste·scroll·검증에 배치", Regex("elementAtByIdOrViewId\\(").findAll(e).count() >= 6)
        val snapSrc = mainSrc("agent/ScreenSnapshot.kt")
        assertTrue(snapSrc.contains("object ViewIdMatcher"))
        assertTrue(snapSrc.contains("fun normalizeQuery(rawId: String): String?"))
        assertTrue(snapSrc.contains("fun isViewIdQuery(rawId: String): Boolean"))
        assertTrue(snapSrc.contains("fun resolveIndex(rawId: String, refs: List<Ref>): Int?"))
        assertTrue(snapSrc.contains("fun notFoundMessage(rawId: String): String"))
        assertFalse("순수 Kotlin 유지", snapSrc.contains("import android."))
    }

    // ─────────── ③ ScreenModel 구조 결함 수리 ───────────

    @Test
    fun screenModelStructureFixesFor1127() {
        val model = mainSrc("agent/ScreenModel.kt")
        // ① isVisibleToUser=false 서브트리 절단 제거 — 자신만 수집 제외, 자식은 반드시 계속 재귀
        assertFalse("서브트리 절단 제거", model.contains("if (!n.isVisibleToUser) return"))
        assertTrue(model.contains("val visible = n.isVisibleToUser && r.width() > 1 && r.height() > 1"))
        assertTrue("자신만 interesting 수집에서 제외", model.contains("if (visible) {"))
        assertTrue("자식 재귀 탐색 유지", model.contains("walk(c, pkg, window, out, nodes, depth + 1, stopAt)"))
        assertTrue("깊이·예산 가드 유지", model.contains("if (nodes.size >= stopAt || depth > 40) return"))
        assertTrue(
            "visible 블록이 자식 재귀보다 먼저 온다",
            model.indexOf("if (visible) {") in 0 until model.indexOf("for (i in 0 until n.childCount)"),
        )

        // ② ACTION_CLICK / ACTION_LONG_CLICK 인식
        assertTrue(model.contains("private fun hasClickAction(n: AccessibilityNodeInfo): Boolean"))
        assertTrue(model.contains("private fun hasLongClickAction(n: AccessibilityNodeInfo): Boolean"))
        assertTrue(model.contains("AccessibilityNodeInfo.ACTION_CLICK"))
        assertTrue(model.contains("AccessibilityNodeInfo.ACTION_LONG_CLICK"))
        assertTrue(model.contains("val clickable = n.isClickable || hasClickAction(n)"))
        assertTrue(model.contains("val longClickable = n.isLongClickable || hasLongClickAction(n)"))
        assertTrue("역할 분류에도 클릭 액션 반영", model.contains("if (n.isClickable || hasClickAction(n)) \"아이콘\" else \"이미지\""))
        assertTrue(model.contains("n.isClickable || hasClickAction(n) -> \"항목\""))

        // ③ TYPE_SYSTEM 창 필터 완화
        assertTrue(model.contains("val validSize = b.width() > 1 && b.height() > 1 && b.right > 0 && b.bottom > 0 && b.left < screenW && b.top < screenH"))
        assertTrue(model.contains("if (!(w.isActive || w.isFocused) && !validSize) continue"))
        assertFalse("기존 무조건 continue 제거", model.contains("if (!(w.isActive || w.isFocused)) continue\n                    val root"))
        assertTrue("키보드 TYPE_INPUT_METHOD 분리 유지", model.contains("AccessibilityWindowInfo.TYPE_INPUT_METHOD ->"))
        assertTrue("TYPE_SYSTEM 은 [팝업]으로", model.contains("binds += WindowBind(root, pkg, SnapWindow.POPUP)"))
    }

    // ─────────── ④ ScreenChangeStore 보관 120건 · 썸네일 최근 60건 ───────────

    @Test
    fun screenChangeStoreRetention120For1127() {
        assertEquals(120, ScreenChangeStore.MAX_FRAMES)
        assertEquals(60, ScreenChangeStore.MAX_THUMBNAIL_FRAMES)
        assertEquals(600, ScreenChangeStore.MAX_SUMMARY_CHARS)
        assertEquals(3, ScreenChangeStore.SUMMARY_LIMIT)
        assertEquals("보관 120건(썸네일 최근 60건)", ScreenChangeStore.retentionLabel())
        assertTrue("썸네일 메모리 상한 ≈ 3.8MB", ScreenChangeStore.MAX_THUMBNAIL_FRAMES.toLong() * ScreenChangeStore.MAX_THUMBNAIL_BYTES <= 60L * 64 * 1024)

        val diff = FrameDiff(
            diffPercent = 25.0,
            changedRegion = NormalizedRect(0f, 0f, 0.5f, 0.5f),
            avgRgb = Rgb(255, 255, 255),
            changedCells = 64,
            mad = 63.75,
        )
        val total = 125
        for (i in 0 until total) {
            val thumb = ByteArray(256) { (it + i).toByte() }
            val f = ScreenChangeStore.add(1000L + i, diff, thumb, listOf(OcrLine("확인 $i", 10, 20, 110, 60)))
            assertNotNull(f)
        }
        val snap = ScreenChangeStore.snapshot()
        assertEquals("최근 120건 보존", 120, snap.size)
        assertEquals("가장 오래된 5건 밀어냄", 6L, snap.first().id)
        assertEquals(total.toLong(), snap.last().id)
        val older = snap.filter { it.id <= 65L }
        val newer = snap.filter { it.id > 65L }
        assertEquals(60, older.size)
        assertEquals(60, newer.size)
        assertTrue("오래된 60건은 썸네일만 비움", older.all { it.thumbnailBytes.isEmpty() })
        assertTrue("최근 60건은 썸네일 유지", newer.all { it.thumbnailBytes.size == 256 })
        assertEquals("썸네일 총량 60×256B", 60 * 256, snap.sumOf { it.thumbnailBytes.size })

        // 오래된 프레임도 메타데이터·OCR·시각·변화율·영역 기록은 그대로 남는다
        val oldest = older.first()
        assertEquals(1005L, oldest.timestampMs)
        assertEquals(25.0, oldest.diffPercent, 0.0001)
        assertEquals(Rgb(255, 255, 255), oldest.avgRgb)
        assertNotNull(oldest.changedRegion)
        assertEquals(0f, oldest.changedRegion!!.x1, 0.0001f)
        assertTrue(oldest.changed)
        assertEquals(listOf("확인 5"), oldest.ocrLines.map { it.text })

        // 변화 없는 연속 프레임도 120건 보존 + 썸네일은 최근 60건만
        ScreenChangeStore.clear()
        val zero = FrameDiff(0.0, null, Rgb(0, 0, 0), 0, 0.0)
        for (i in 0 until 70) {
            val f = ScreenChangeStore.recordFrame(2000L + i, zero, ByteArray(16) { 1 }, emptyList())
            assertNotNull(f)
        }
        val zs = ScreenChangeStore.snapshot()
        assertEquals(70, zs.size)
        assertTrue(zs.take(10).all { it.thumbnailBytes.isEmpty() })
        assertTrue(zs.takeLast(60).all { it.thumbnailBytes.size == 16 })
        assertTrue(zs.all { !it.changed })

        // toPromptSummary — 기존처럼 600자 상한 · 변화 프레임 최근 3건만
        ScreenChangeStore.clear()
        for (i in 0 until 5) {
            ScreenChangeStore.add(3000L + i, diff, ByteArray(0), listOf(OcrLine("글자$i", 0, 0, 10, 10)))
        }
        val summary = ScreenChangeStore.toPromptSummary()
        assertTrue(summary, summary.startsWith("[화면 변화 저장소] 최근 3건 / 전체 5건"))
        assertTrue(summary.length <= ScreenChangeStore.MAX_SUMMARY_CHARS)
        assertTrue(summary.contains("글자4"))
        assertFalse(summary.contains("글자1"))

        // 소스 불변식 · 진단 화면 안내
        val store = mainSrc("agent/ScreenChangeStore.kt")
        assertTrue(store.contains("const val MAX_FRAMES = 120"))
        assertTrue(store.contains("const val MAX_THUMBNAIL_FRAMES = 60"))
        assertTrue(store.contains("fun retentionLabel(): String = \"보관 \${MAX_FRAMES}건(썸네일 최근 \${MAX_THUMBNAIL_FRAMES}건)\""))
        assertTrue(store.contains("trimThumbnailsLocked()"))
        assertTrue(store.contains("const val MAX_SUMMARY_CHARS = 600"))
        assertTrue(store.contains("const val SUMMARY_LIMIT = 3"))
        val hub = mainSrc("ui/SettingsHub.kt")
        assertTrue(hub.contains("ScreenChangeStore.retentionLabel()"))
        assertTrue(hub.contains("nox_frames_retention"))
        assertTrue("기존 비우기 버튼 유지", hub.contains("nox_btn_frames_clear") && hub.contains("\"비우기\""))
        assertTrue(hub.contains("ScreenChangeStore.clear()"))
    }

    // ─────────── ⑤ 하단 유리구슬 미표시 긴급 수리 ───────────

    @Test
    fun glassPillMustShowWithBlurFallbackFor1127() {
        // 무블러 폴백 플래그 — FLAG_BLUR_BEHIND 만 제거하고 터치/포커스 플래그는 유지
        val withBlur = TaskStatusGlassPill.windowFlagsFor(31)
        assertTrue((withBlur and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) != 0)
        val fallback = TaskStatusGlassPill.fallbackFlags(withBlur)
        assertTrue("블러 플래그 제거", (fallback and WindowManager.LayoutParams.FLAG_BLUR_BEHIND) == 0)
        assertTrue((fallback and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0)
        assertTrue((fallback and WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0)
        assertTrue((fallback and WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0)
        assertEquals("블러 없는 플래그는 그대로", TaskStatusGlassPill.WINDOW_FLAGS, TaskStatusGlassPill.fallbackFlags(TaskStatusGlassPill.WINDOW_FLAGS))

        // hiddenDepth 안전 보정 — 음수 고착 방지
        assertEquals(0, TaskStatusGlassPill.safeHiddenDepth(-3))
        assertEquals(0, TaskStatusGlassPill.safeHiddenDepth(0))
        assertEquals(2, TaskStatusGlassPill.safeHiddenDepth(2))

        // 소스 불변식 — 블러 예외 시 로그 + 무블러 재시도 · attached=false 유지 · hiddenDepth 보정 + showWin 보장
        val o = mainSrc("agent/Overlay.kt")
        assertTrue(o.contains("fun fallbackFlags(flags: Int): Int = flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()"))
        assertTrue(o.contains("fun safeHiddenDepth(depth: Int): Int = depth.coerceAtLeast(0)"))
        assertTrue("addView 실패를 삼키지 않고 예외를 잡는다", o.contains("val first = runCatching { wm.addView(w.view, w.params) }"))
        assertTrue("첫 실패 예외 원인 기록", o.contains("val firstErr = errText(first.exceptionOrNull())"))
        assertTrue("FLAG_BLUR_BEHIND 제거", o.contains("w.params.flags = TaskStatusGlassPill.fallbackFlags(w.params.flags)"))
        assertTrue("blurBehindRadius = 0 (API 31+)", o.contains("if (android.os.Build.VERSION.SDK_INT >= 31) w.params.blurBehindRadius = 0"))
        assertTrue("무블러 폴백 재시도", o.contains("val retry = runCatching { wm.addView(w.view, w.params) }"))
        assertTrue("실패 사유를 DiagnosticLog 에 1회 기록", o.contains("DiagnosticLog.record(") && o.contains("attachFailLogged"))
        assertTrue("실패 시 attached=false 유지", o.contains("w.attached = false"))
        assertTrue("다음 render 에서 재시도 안내", o.contains("다음 render 에서 재시도"))
        assertTrue("hiddenDepth 안전 보정", o.contains("hiddenDepth = TaskStatusGlassPill.safeHiddenDepth(hiddenDepth)"))
        assertTrue("attach 성공 시 showWin 보장", o.contains("if (hiddenDepth > 0) hideWin(w) else showWin(w)"))
        assertTrue("작업 시작 감지 prevRunning", o.contains("private var prevRunning = false") && o.contains("val justStarted = !prevRunning && showRun"))
        assertTrue("작업 시작 시 hiddenDepth = 0 + showWin", o.contains("hiddenDepth = 0") && o.contains("pillWin?.let { showWin(it) }"))
        assertTrue("onAttached 로 attached=true 공통 처리", o.contains("private fun onAttached(w: Win)"))
    }

    // ─────────── ⑥ 버전 · README ───────────

    @Test
    fun versionBumpedTo1127AndReadmeFor1127() {
        val props = src("version.properties")
        assertTrue(props.contains("versionCode=127"))
        assertTrue(props.contains("versionName=1.0.127"))
        assertEquals("1.0.127", BuildConfig.VERSION_NAME)
        assertEquals(127, BuildConfig.VERSION_CODE)

        val readme = src("README.md")
        assertTrue(readme.contains("## NOX 1.0.127"))
        assertTrue("1.0.127 이 1.0.126 위에 있다", readme.indexOf("## NOX 1.0.127") in 0 until readme.indexOf("## NOX 1.0.126"))
        listOf(
            "ActionRouteCache", "forceFreshModel", "MAX_CONSECUTIVE_CACHE_FAIL", "{{VAULT:", "staleOnScreen",
            "elementAtByIdOrViewId", "ViewIdMatcher", "key1", "id:key1",
            "hasClickAction", "hasLongClickAction", "ACTION_CLICK", "TYPE_SYSTEM",
            "MAX_THUMBNAIL_FRAMES", "MAX_FRAMES", "retentionLabel", "보관 120건(썸네일 최근 60건)", "Version1127Test.kt",
            "fallbackFlags", "safeHiddenDepth", "hiddenDepth", "무블러 폴백", "blurBehindRadius = 0", "attachFailLogged",
        ).forEach { kw -> assertTrue("README 에 $kw", readme.contains(kw)) }
        assertTrue(rootFile("app/src/test/java/com/nexus/agent/Version1127Test.kt").isFile)
    }
}
